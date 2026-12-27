# Messaging app: an end-to-end encrypted messenger, designed and built end to end

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--system-design-full-systems-messaging-app.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Author: Animesh Kumar Dubey

The chat basics are in [../../chat-app/](../../chat-app/); this lesson is the full WhatsApp-style messenger built on them.

Related lessons: [../../notification-service/](../../notification-service/) (push at scale),
[../../messaging/exactly-once/](../../messaging/exactly-once/) (dedupe and idempotency),
[../../scalability/sticky-sessions/](../../scalability/sticky-sessions/) (routing a client to the server that holds its connection),
[../../unique-id-generator/](../../unique-id-generator/) (ids without coordination).

This is the answer to the interview question "design a messenger like WhatsApp or Signal", given as working code: Node.js 22, standard library only, about 8,000 lines with tests and scripts. Every device holds its own keys; the server routes and stores ciphertext and never sees a message. **It is a teaching model, not audited cryptography**: the protocols follow the published Signal designs in simplified form, and real products add much more (sealed sender, key transparency, post-quantum key exchange, formal verification). Do not ship this crypto.

![Architecture](docs/architecture.png)

## The problem

A billion people send each other short messages from phones that are switched off, in tunnels, or on flaky mobile networks, and they expect three things: the message arrives on every device of the person they wrote to, exactly once and in the order it was written; nobody in between can read it, not even the company running the servers; and it still works at midnight on New Year's Eve, when the whole country sends "Happy New Year" in the same minute. Those three pull against each other. Encryption to every device means one ciphertext per device. Delivery to phones that are offline means storing messages on the server. Long-lived connections from hundreds of millions of devices mean that one crashed gateway sends a herd of reconnects at the rest. This lesson builds all of it and measures each trade-off.

## When to use it and when not to

Use this design when:
- people message people (1:1 and groups up to about a thousand members) and expect delivery to every device they own;
- the content must be private from the operator: end-to-end encryption with keys on devices;
- recipients are often offline, so the server must store and forward, then forget;
- clients keep long-lived connections and you need to push to them within a fraction of a second.

Do not use it (or use only parts of it) when:
- the server must read the content (search, moderation, server-side bots, compliance archiving): then use plain TLS to the server and server-side storage, like [../../chat-app/](../../chat-app/);
- it is a broadcast channel to millions of followers: one sender key cannot be rotated for millions of members, and fan-out on write is the wrong shape (see [../photo-feed/](../photo-feed/) for hybrid fan-out);
- messages must be kept forever on the server (a team workspace with history and search): store-and-forward deletes on ack;
- you only need notifications, not conversations: see [../../notification-service/](../../notification-service/).

## Requirements

Functional:
- Register a device with a signed device list; link and unlink more devices (phone is primary; laptop and tablet are linked).
- Send 1:1 and group messages, end-to-end encrypted, to every device of every member and to the sender's own other devices.
- Deliver to offline devices when they come back, with a content-free push wake-up.
- Sent, delivered and read receipts (read receipts can be turned off).
- Photos: encrypted once, uploaded once, the key travels inside the message.
- Groups: add and remove members; a removed member cannot read anything sent afterwards.
- Disappearing messages with a timer per conversation.
- Last seen and online with privacy settings (everyone, contacts, nobody) and reciprocity.
- Safety numbers to verify a contact; a warning when they change.

Non-functional (the numbers this design is sized for; see [Capacity planning](#6-capacity-planning)):
- 20 million daily users at 1x, 2 billion at 100x; 40 messages per user per day, 0.8 billion messages a day at 1x.
- 27,778 messages/s at the daily peak and 83,333/s in the New Year's minute (x3), which is about 950,000 inbox writes/s.
- Delivery latency to an online device: p99 under 500 ms during the spike (the load test measures 414 ms on its virtual clock).
- Durability: an accepted message is never lost before every device has it or its 30 day TTL passes.
- Exactly once and in order per device, per conversation.
- The server never stores, logs or pushes a plaintext. Tests check it.
- A gateway crash (about 500,000 connections in production) must not take the others down; everyone back within about a minute.

## Architecture

The picture above shows the path of one message; the Mermaid diagram below shows the same services.

```mermaid
flowchart LR
  subgraph Devices
    A[Alice's phone<br/>keys, sessions]
    B[Bob's phone]
    L[Bob's laptop]
  end
  subgraph Gateways
    G0[gw-0]
    G1[gw-1]
    REG[(connection registry<br/>device -> gateway, epoch)]
  end
  subgraph Services
    DIR[directory + pre-keys]
    SEND[send + sequencer<br/>dedupe, 409]
    GRP[groups]
    RCPT[receipts]
    PRES[presence]
    PUSH[push]
  end
  subgraph Storage
    INBOX[(per-device inboxes<br/>sharded by user id)]
    DDB[(directory DB)]
    MEDIA[(media blobs, ciphertext)]
  end
  APNS[APNs / FCM]
  A <--> G0
  B <--> G1
  G0 --> DIR --> DDB
  G0 --> SEND --> INBOX
  SEND --> GRP
  SEND -. new entry .-> REG -. which gateway .-> G1
  SEND -. offline device .-> PUSH -. wake, no content .-> APNS -.-> L
  B -- ack --> RCPT --> INBOX
  A -- encrypted photo --> MEDIA
```

### High-level design: the services

| Service | What it does | State | Scales by |
|---|---|---|---|
| Gateway (`src/gateway.js`) | holds long-lived connections, wakes a device when its inbox gets an entry, refuses handshakes over its budget (the simulation sets one; `make run` has no limit, pass `serverOptions: {acceptPerSec}` to `startServer`) | sockets in memory only | more gateways; two random choices to pick one |
| Connection registry (`ConnectionRegistry`) | device -> (gateway, epoch); fenced unregister; a lease drops a dead gateway's devices, fenced by the same epochs | in memory, rebuilt from reconnects | sharded by device id |
| Directory and keys (`src/directory.js`) | users, signed device lists, signed pre-keys, one-time pre-keys (handed out once), tokens | directory DB | sharded by user id |
| Send and sequencer (`src/service.js`) | membership check, "encrypted for exactly these devices" check (409), dedupe, next seq per conversation, one inbox entry per device | `next_seq`, dedupe table | sharded by conversation id |
| Inboxes (`src/inbox.js`) | per-device queue of entries; fetch, ack (delete), TTL, shared group bodies | inbox DB | sharded by user id on a hash ring |
| Receipts | turns the first ack per user into "delivered"; routes read receipts | entries in the sender's inbox | with the inboxes |
| Push (`src/push.js`) | at most one pending wake-up per device (asked again after an hour, since APNs and FCM may lose one), payload `{type, collapseKey}` only | pending set | stateless workers |
| Media (`src/media.js`) | stores ciphertext blobs under random ids for 30 days | blob store | object storage |
| Presence (`src/presence.js`) | last seen rounded to the minute; privacy settings and reciprocity | in memory | sharded by user id |
| Client (`src/device.js`) | all the crypto: X3DH, double ratchet, sender keys, safety numbers, delivery buffer, history sync | on the device | one per device |

The client is the biggest part of the code on purpose: in an end-to-end encrypted messenger the server is a router and a mailbox, and the interesting logic moves to the edge.

### API design

Every `/v1` route except registration needs `Authorization: Bearer <device token>`; `/health` and `/metrics` are open, `/admin` takes the admin token. Bodies are JSON; ciphertext is base64. Full list in [API](#api).

| Call | Request | Response | Notes |
|---|---|---|---|
| `POST /v1/devices` | `{deviceList, deviceId, signedPreKey, oneTimePreKeys, proof}` | `201 {deviceId, token, reinstall, retired}` | the device list is signed by the account identity key; `proof` is signed by the device's own key (signed lists are public, so having one proves nothing) |
| `GET /v1/keys/{userId}` | | `{bundles: [...]}` | pops one one-time pre-key per device; falls back to the signed pre-key when the stock is empty |
| `POST /v1/messages` | `{conversationId, clientMsgId, shared?, devices: [{deviceId, body?}], ttlSec?}` | `200 {seq, prev, serverTs, deduped}` or `409 {missing, extra, members?}` | idempotent by `(sender device, clientMsgId)` |
| `GET /v1/inbox?wait=` | | `{entries, gateway, preKeys}` | long poll stands in for a socket; 503 when its gateway dies; one waits per device, a newer one ends it; `preKeys` is the server's stock, the device tops up from it |
| `POST /v1/inbox/ack` | `{ids}` | `{acked}` | deletes entries; first ack per user = "delivered" receipt |
| `POST /v1/receipts` | `{conversationId, seqs}` | | read receipts |
| `POST /v1/media` | ciphertext bytes | `{blobId, size, sha256}` | random 96-bit id, no content type kept |

Why a 409 and not "the server fans out to the devices it knows": the server cannot encrypt, so the sender must encrypt for each device itself. If the sender's view of the device list is stale (Bob just linked a tablet), the server refuses and names the missing and extra devices; the client fetches the new signed list, verifies it, encrypts for the new device and resends with the same `clientMsgId`. That makes the device list part of the send contract. For a group the 409 also names the `members`, because the sender may not have fetched the notice about a new or removed member yet.

**Who may register?** This lesson has no phone numbers and sends no SMS, so the first registration of a free user id is open to anyone. A real service verifies the phone number there. After that the id is protected: a device that is already registered can only register again with a signature by its own key, and a new account key for an existing user (a reinstall, which retires every old device and deletes what waits for them) needs the token of one of that user's devices, or an admin token in place of the phone number check. Only an admin token you chose yourself (the environment variable `ADMIN_TOKEN`) counts for that: the default `dev-admin-token` is printed in this guide, so it plays gateway crashes and proves nothing. Without either the answer is 403. A device that registers again gets a new token and keeps its stock of one-time pre-keys on the server, so a key that was handed out never comes back. The worked examples run in one process and skip that check.

### Data model

Shown as tables; this lesson keeps them in memory with the same keys.

| Table | Key | Columns | Index / partition | Lifetime |
|---|---|---|---|---|
| `users` | `user_id` | identity public key, settings (last seen, read receipts) | by `user_id` | forever |
| `device_lists` | `user_id` | list of device ids, version, signature by the identity key | by `user_id` | replaced on link / unlink |
| `devices` | `device_id` (`bob.968fc0b5`) | user id, identity key, signed pre-key + signature, token hash | by `user_id` | until unlinked; the row stays as retired, so the id is never used again |
| `one_time_prekeys` | `(device_id, prekey_id)` | public key | by `user_id`; popped atomically | deleted when handed out |
| `conversations` | `conversation_id` (`dm:alice:bob`, `g:<id>`) | kind, `next_seq` | by `conversation_id` (sequencer shard) | forever |
| `group_members` | `(group_id, user_id)` | role, joined at | plus index by `user_id` | until removed |
| `send_dedupe` | `(sender_device_id, client_msg_id)` | seq, response | by sender | 7 days |
| `device_cursor` | `(device_id, conversation_id)` | last seq written to that device (the `prev` link) | with the inbox | while the device exists |
| `inbox` | `(user_id, device_id, entry_id)` | type, conversation, seq, prev, from, ciphertext or `shared` body id, server time, expires | **partitioned by `user_id`** | deleted on ack, else 30 day TTL (shorter with a disappearing timer, never longer) |
| `message_bodies` | `body_id` | ciphertext shared by a group's device entries, refcount | with the sender's inbox shard | freed when the last pointer is acked |
| `receipt_state` | `(conversation_id, seq)` | sender, number of recipients, who got it, who read it | by `conversation_id` | 30 days, also when everyone has read it |
| `media_blobs` | `blob_id` (random) | ciphertext, size, sha256 | object store | 30 days |
| `connections` | `device_id` | gateway, epoch, since | registry shard by `device_id` | while connected |

What the server sees in an inbox entry (from the e2ee golden file): fields `conversationId, expiredBefore, from, fromDevice, id, meta, own, prev, seq, serverTs, shared, type`; a body is `{c, h, x}` (ciphertext, ratchet header, X3DH header on a first message); the X3DH header is `{ek, ik, opkId, spkId}`. There is no text field to leak.

### Sending a message (sequence)

```mermaid
sequenceDiagram
  participant A as Alice's phone
  participant S as send + sequencer
  participant I as inboxes (Bob's shard)
  participant G as gateway of Bob's phone
  participant B as Bob's phone
  participant P as push
  A->>S: POST /v1/messages {clientMsgId, devices:[phone, laptop]}
  S->>S: member? exact device set? dedupe? seq = next_seq++
  S->>I: entry(bob.phone, seq, prev, c) and entry(bob.laptop, ...)
  S-->>A: 200 {seq, prev}
  S-->>G: phone is connected (registry, epoch 3): wake
  G-->>B: entries ready
  S-->>P: laptop offline: one wake-up, no content
  B->>B: decrypt, order by prev, show
  B->>I: POST /v1/inbox/ack {ids}
  I->>A: receipt "delivered" (an entry in Alice's inbox)
```

## How it works

![Algorithms](docs/algorithms.png)

The picture has the four mechanisms; each is a deep dive below.

### Deep dive 1: end-to-end encryption (X3DH, double ratchet, safety numbers)

- **Keys.** Each device has an X25519 identity key (and an Ed25519 key that signs), a signed pre-key, and a stock of one-time pre-keys uploaded to the directory. The account's identity key signs the list of its devices. ([src/identity.js](src/identity.js))
- **First contact while the other side is offline (X3DH).** Alice fetches Bob's bundle (identity key, signed pre-key and its signature, one one-time pre-key). Four Diffie-Hellman results go through HKDF into one shared secret. Bob does not need to be online; the first message carries Alice's ephemeral key and which pre-keys Alice used, so Bob can compute the same secret later. A one-time pre-key is handed out once (`20 -> 19` in the golden); when the stock is empty the bundle has none and the first message still works with the signed pre-key alone (weaker against replay, so devices top up when the server's stock is below 5). Bob deletes the private half only after the first message really opened: otherwise anyone could burn Bob's keys with garbage that names their ids. ([src/session.js](src/session.js), [src/crypto.js](src/crypto.js))
- **Double ratchet.** Every message gets its own key from a symmetric chain (HMAC), and every change of direction mixes in a new DH result, so keys move forward and old ones are deleted. Message keys are AES-256-GCM keys and nonces; out-of-order messages decrypt from stored skipped keys (a gap of at most 1,000, up to 2,000 kept). The conversation id is authenticated with every pairwise message, so the server cannot show a private message in another chat. A failed decrypt rolls the session back, so a tampered message cannot break it.
- **What a thief with a copy of Bob's session state can read** (golden `e2ee.json`): a message Bob already read, no (forward secrecy: its key is gone); the next message on the same chain, yes; after Bob replies once, still yes (the stolen state contains Bob's next ratchet private key); after two turns, no (break-in recovery: fresh DH keys the thief never saw). The two-turn result is easy to get wrong in a test (one turn is not enough), and it is how the published design behaves.
- **Safety numbers.** 60 digits made from both identity keys, the same on both phones. When Bob reinstalls, Bob's identity key changes, the number changes and Alice is warned. If Alice had marked Bob as verified, sending stops until Alice verifies again ("safety number with bob changed; verify it before sending").
- **Ghost devices.** A malicious server could add its own device to Bob's account and receive a copy of everything. The client only encrypts to devices on a list signed by Bob's identity key, pinned on first use; `bob.0badc0de` is refused. An older list is genuinely signed too, but may still name an unlinked laptop, so a list with a lower version than the known one is ignored.
- **Crossed sessions.** When two devices start a session at the same moment, each has a session the other did not choose. The client keeps up to four older sessions per remote device and promotes the one that decrypts (`bug_crossed_first_messages_break_decryption`). The real HTTP load test found this one (84 crossed sessions in a typical run).

### Deep dive 2: multi-device and groups (fan-out on the client)

- **One copy per device.** A message to Bob is encrypted separately for each of Bob's devices and for each other device of the sender (so Alice's laptop shows what Alice's phone sent). Bob with a phone, laptop and tablet means 3 copies; the first send after the tablet was linked got a 409 and was retried: 1 + 3 = 4 encryptions.
- **Linking a device.** The primary signs a new device list. The new device gets recent history from the primary as one encrypted blob (`POST /v1/media`); the key and the blob id go device to device, encrypted (`POST /v1/messages/direct`). The server never sees it in the clear. The message with the key opens only once, so the new device keeps the key until the blob has arrived: a connection lost in between only means trying again. Adding a device does not change the safety number (it covers identity keys, not devices); contacts see a "new device" notice instead.
- **Groups with pairwise fan-out** cost one encryption and one upload per member device: 1,433 encryptions and 459,993 bytes of ciphertext for every message to a 1,024 member group.
- **Groups with sender keys.** Each member has a sender key (a chain key plus an Ed25519 signing key) and sends it once to every other member device, pairwise encrypted. After that a message is one encryption, signed, stored once as a shared body with one pointer per recipient device: 240 bytes of ciphertext for the same group. The request still names every recipient device (that is what the server checks for the 409), so its JSON is about 42 KB here and grows with the group. The cost moves to membership changes. The first message to a device carries the key, so when a disappearing timer deletes that message, the server keeps the key part for the normal 30 days, and tells the sender when even that ran out; otherwise the device could not read anything that sender writes later.
- **Removal and rotation.** When Dave is removed, every remaining member makes a new sender key (`5d24f2d1 -> 8b4cad1e`) and distributes it to the remaining devices. With the new ciphertext Dave "cannot decrypt"; without the rotation (the bug this lesson's regression test names) Dave would read "Plan B: the roof terrace". An unlinked device (a stolen laptop) holds the same keys as a removed member, so everyone who learns that a device left a list rotates too. A new member, Eve, gets the full member list with the notice and the chain from its current position, not the past. Only admins change members, and the creator is the only admin: when they remove themselves, nobody can change the group any more (real messengers promote someone).
- **Media.** The photo is encrypted once with a random key, uploaded once (200,000 bytes become 200,016; with the message that carries the key, 200,524 bytes go up), and the key, the blob id and the hash travel inside the message. The blob id is random, so the server cannot link two copies of the same file.

### Deep dive 3: store-and-forward delivery, ordering and receipts

- **Order is the server's sequence number per conversation**, not anyone's clock. Dave's phone is 180 s slow: by phone clocks "I do!" would appear before "Who has the champagne?". Each inbox entry also carries `prev`, the seq of the previous entry this device got in that conversation, so the device can tell a real gap (wait) from a seq that simply was not for it (a group message to another member's device). The delivery buffer ([src/delivery.js](src/delivery.js)) holds an entry until its `prev` has arrived: arrivals `3, 1, 1, 2` give `[] [1] [] [2,3]`. A device sends the messages of one conversation one after another, so two quick ones cannot overtake each other on the way.
- **Exactly once** is two dedupes. Sender side: a lost send response makes the client resend the same envelope with the same `clientMsgId`; the server answers from its dedupe table (`seq 8, deduped true`). Receiver side: a lost ack makes the inbox hand the entry out again; the device drops what it already delivered (2 duplicates dropped). Nothing counts as delivered before the network part (the device list of a new contact) is through, so a lost connection means "again later", not "lost". The ack deletes the entry, so the server forgets the ciphertext once every device has it; who wrote to whom, when, and who read it stays for 30 days (`receipt_state`).
- **Offline delivery.** Five messages wait for Bob; Push sends one wake-up and coalesces the other four, payload `{"type":"wake","collapseKey":"inbox"}`. APNs and FCM promise best effort only, so a wake-up that brought nobody back counts as pending for an hour; the next message after that sends another. Bob reconnects to any gateway and gets all five in order; then Bob's inbox is empty.
- **Receipts** are unsequenced entries routed to the sender's devices: sent (server accepted), delivered (first ack by any of the recipient's devices), read. In a group, a message is "read" only when every member has read it. With read receipts off, the sender sees "delivered" only.
- **Disappearing messages.** The timer is set by a message in the conversation, so only the devices know it: they delete delivered messages on their next `sweep()` after it ran out (the app calls it, for example every few seconds), and give it to the server as `ttlSec` with each send, which shortens the inbox TTL, so an undelivered copy expires. The next entry is relinked past the expired ones (`expiredBefore`), however many expired in one sweep, so a device is not stuck waiting for a gap that will never fill (`bug_expired_entry_blocks_later_messages`, `bug_several_expired_entries_block_later_messages`). One gap the server cannot close: the expired copy was followed by a message of the device itself. So a device that finds its inbox empty of what it waits for lets go of the gap (`bug_own_message_behind_expired_entry_blocks_the_conversation`).
- **Presence.** Last seen is rounded to the minute and shown according to the owner's setting (contacts only by default); someone who hides their own last seen cannot see anyone else's.

### Deep dive 4: gateways, the connection registry and the reconnect storm

- **Routing.** A device connects to one gateway (two random choices, the less loaded one wins: 48 to 52 connections per gateway for 400 devices on 8). The registry maps device -> (gateway, epoch). After writing an inbox entry the server wakes the gateway that holds the device; if none does, Push wakes the phone.
- **Fencing with epochs.** Every registration gets a higher epoch. When gw-1 dies and the device reconnects to gw-2, gw-1's late "disconnect" carries the old epoch and is ignored. Without epochs the device would look offline until it reconnected again (`bug_stale_disconnect_unregisters_reconnected_device`). The lease of a dead gateway is fenced in the same way: when gw-1 is back before its lease runs out, the devices that connected to it since stay registered (`bug_expired_lease_drops_devices_of_a_restarted_gateway`).
- **The storm.** When a gateway dies, all its devices reconnect at once. In this model each gateway has a handshake budget (TLS, auth, registry write); refusing a handshake costs work too. With fixed 1 s retries the whole herd arrives in the same 100 ms (2,001 attempts), burns the budget on refusals and, if refused work can pile up for a second, never recovers: 152 of 2,001 devices back after 10 minutes and 1,107,852 refused handshakes. Exponential backoff without jitter recovers but slowly (p99 301 s). Full jitter (a random delay in `[0, min(cap, base * 2^n))`) spreads them out: peak 293 per 100 ms, p99 about 40 s either way. Clients must jitter; the server must make refusals cheap.
- **Rebalancing.** New gateways start empty. Draining 10% of the old gateways' connections per round (a "please reconnect" with jitter) brings max/mean from 1.25 to 1.04 in five rounds without a storm.

## Worked examples

Six scenarios, each written to a golden file in [tests/regression/golden/](tests/regression/golden/) and checked by the regression tests. Run them with `make run-all` (or `node scripts/run-scenarios.js`). The output below is real.

### 1. End-to-end encryption (`e2ee.json`)

```
Bob was offline; Alice used Bob's pre-key bundle (one-time pre-keys 20 -> 19)
the server stores entries with fields [conversationId, expiredBefore, from, fromDevice, id, meta, own, prev, seq, serverTs, shared, type]; a body is {c, h, x}, the X3DH header {ek, ik, opkId, spkId}
ciphertext sizes 317, 329, 317 bytes; plaintext found in server storage: 0
Bob got #1 "Happy New Year, Bob!", #2 "Are you coming to the party?", #3 "Bring the sparklers"
a thief copies Bob's session state: past message cannot decrypt; same chain before Bob replies read: One more thing before you reply; after one turn read: Great, the address is on the invite; after two turns cannot decrypt
safety number on both phones: 41533 52238 66269 16689 03254 29846 48370 61206 86376 50107 69647 79188 (equal: true)
Bob reinstalls: 14404 56295 35088 29878 65681 57454 41533 52238 66269 16689 03254 29846 (changed: true); warnings safety-number-changed; send to the verified contact: safety number with bob changed; verify it before sending
after Alice re-verifies: sent as #9; the new phone got "Did you get my last message?"
malicious server adds bob.0badc0de: server asks for bob.0badc0de, which is not on bob's signed device list
Carol uploaded 3 one-time pre-keys, 5 bundles fetched: 2 served without one; the first message still decrypts: "hi carol"
```

### 2. Multi-device (`multidevice.json`)

```
alice to bob (phone only)                        1 copies, 1 encryptions, 325 bytes up, 1 attempt(s)
alice to bob (phone, laptop, tablet)             3 copies, 4 encryptions, 927 bytes up, 2 attempt(s)
bob from laptop (alice + 2 more devices of bob)  3 copies, 5 encryptions, 697 bytes up, 2 attempt(s)
alice to bob after the tablet is unlinked        2 copies, 5 encryptions, 513 bytes up, 2 attempt(s)
linked laptop imported 1 message(s) from an encrypted history blob: "Countdown starts at 23:59"
each of Bob's devices got "Ten seconds!" | "Ten seconds!" | "Ten seconds!"; Alice got "Happy New Year!!"; Bob's other devices got their own message "Happy New Year!!" | "Happy New Year!!"
Alice's warnings: new-device bob.0205b730, new-device bob.968fc0b5; safety number unchanged by new devices: true; tablet retired: true; 409 retries: 2
```

"Encryptions" counts every attempt: after a 409 the message is encrypted again for all devices, which is why it can be larger than the number of copies (1 + 3 = 4, and 3 + 2 = 5 after the unlink).

### 3. Groups (`groups.json`)

```
   8 members (11 devices) pairwise    first message: 10 encryptions, 3,170 B up; second message: 10 encryptions, 3,170 B up
   8 members (11 devices) sender-keys first message: 11 encryptions, 5,006 B up; second message: 1 encryptions, 236 B up
  64 members (91 devices) pairwise    first message: 90 encryptions, 28,530 B up; second message: 90 encryptions, 28,530 B up
  64 members (91 devices) sender-keys first message: 91 encryptions, 43,166 B up; second message: 1 encryptions, 236 B up
 256 members (360 devices) pairwise    first message: 359 encryptions, 113,803 B up; second message: 359 encryptions, 115,239 B up
 256 members (360 devices) sender-keys first message: 360 encryptions, 171,479 B up; second message: 1 encryptions, 240 B up
1024 members (1,434 devices) pairwise    first message: 1,433 encryptions, 459,993 B up; second message: 1,433 encryptions, 459,993 B up
1024 members (1,434 devices) sender-keys first message: 1,434 encryptions, 689,513 B up; second message: 1 encryptions, 240 B up
dave removed: sender key 5d24f2d1 -> 8b4cad1e; dave with the new ciphertext: cannot decrypt; without rotation dave reads "Plan B: the roof terrace"; dave received nothing: true
eve joins: got "Welcome Eve", saw earlier messages: false
photo 200,000 B: 1 encrypted blob, 200,524 B up (the blob once, plus the message that carries its key); members decrypted true, true, true; plaintext on server 0
```

"B up" is ciphertext. The JSON of the request adds base64 and the id of every recipient device: for the 1,024 member sender-key message about 42 KB around the 240 bytes.

### 4. Delivery (`delivery.json`)

```
bob offline: 5 entries wait, 1 wake-up sent (4 coalesced), payload {"type":"wake","collapseKey":"inbox"}
bob reconnects to gw-0: #1 msg 1, #2 msg 2, #3 msg 3, #4 msg 4, #5 msg 5; inbox now 0
lost ack: first poll "msg 6", "msg 7"; the inbox redelivers them, second poll delivers (nothing) new (2 duplicates dropped); inbox 0
lost send response: resent with the same client id -> seq 8, deduped true (server dedupes 1); bob got "msg 8"
receipts: afterSend sent, afterBobFetched delivered, afterBobRead read, groupAfterOneOfTwoRead delivered, groupAfterBothRead read, readReceiptsOff delivered
arrival order 3, 1, 1, 2 -> delivered [] [1] [] [2,3] (1 duplicate, held at most 2)
dave's clock is -180 s off: by server seq "Who has the champagne?", "I do!"; by client clock "I do!", "Who has the champagne?"
disappearing (60 s): on bob before true, swept {"bob":1,"alice":1}, on bob after false; offline laptop: 1 copy expired on the server, then got "And this one too" (held behind a gap: 0)
presence: bobContactsOnly hidden, afterBobAddsAlice online true, aliceHidesLastSeen hidden
```

### 5. Gateways (`gateways.json`)

```
400 devices on 8 gateways: 48 to 52 each; u7.a59dd35a -> gw-5 epoch 1; delivered live: 1
late disconnect from a dead gateway, with epochs: still routable true; without: false
storm, refused work up to 0.5 s, fixed       2,001/2,001 back, 23,371 refused handshakes, peak 2,001 per 100 ms, p50 13 s, p99 25 s
storm, refused work up to 0.5 s, exponential 2,001/2,001 back, 12,363 refused handshakes, peak 2,001 per 100 ms, p50 91 s, p99 301 s
storm, refused work up to 0.5 s, full-jitter 2,001/2,001 back, 7,267 refused handshakes, peak 293 per 100 ms, p50 15.24 s, p99 39.92 s
storm, refused work up to 1 s, fixed       152/2,001 back, 1,107,852 refused handshakes, peak 2,001 per 100 ms, p50 never (in 10 min), p99 never (in 10 min)
storm, refused work up to 1 s, exponential 2,001/2,001 back, 12,363 refused handshakes, peak 2,001 per 100 ms, p50 91 s, p99 301 s
storm, refused work up to 1 s, full-jitter 2,001/2,001 back, 7,330 refused handshakes, peak 293 per 100 ms, p50 15.79 s, p99 40.13 s
2 gateways added: max/mean 1.25; drain rounds: #1 1.2, #2 1.16, #3 1.12, #4 1.08, #5 1.04
inbox shards 8 -> 9 over 100,000 users: ring moves 0.141, modulo 0.888, ideal 0.111; live move: 288 of 2,000 entries, readable after 2,000
```

Read the first fixed row with care: when refused work is cheap (it can only pile up for half a second) fixed retries happen to win this small model on p99. The honest lesson is the second fixed row: the same policy turns metastable as soon as refusals cost a little more, while full jitter is within a few percent in both. You pick the policy that cannot fall off the cliff.

### 6. Capacity (`capacity.json`)

```
  1x (20M users): 83,333 msg/s at New Year, 950,000 inbox writes/s, 9.8M connections on 26 gateways, 0.2 TB inbox, 1.1 PB media, 8 sequencer / 32 inbox shards
 10x (200M users): 833,333 msg/s at New Year, 9,500,000 inbox writes/s, 98M connections on 255 gateways, 1.6 TB inbox, 10.8 PB media, 64 sequencer / 256 inbox shards
100x (2,000M users): 8,333,333 msg/s at New Year, 95,000,000 inbox writes/s, 980M connections on 2,548 gateways, 16.2 TB inbox, 108 PB media, 512 sequencer / 2048 inbox shards
```

### Usage

```js
import { MessengerServer, Device, LocalTransport, SimClock, seededBytes } from './src/index.js';

const clock = new SimClock();
const rand = seededBytes(7);
const server = new MessengerServer({ clock, rand });
const mk = (userId) => new Device({ userId, rand, clock, transport: new LocalTransport(server), primary: true });
const alice = mk('alice'), bob = mk('bob');
await alice.register(); await bob.register();
await alice.sendText(alice.dm('bob'), 'Happy New Year, Bob!');
console.log(await bob.poll()); // [{ conversationId: 'dm:alice:bob', seq: 1, from: 'alice', text: 'Happy New Year, Bob!', ... }]
```

## Real-world examples

Kept factual and hedged; details change and some are not public.

- **Signal** publishes the specifications this lesson simplifies: X3DH (now PQXDH with a post-quantum key), the Double Ratchet, Sesame for multi-device session management, and sender keys for groups in its libsignal library. Safety numbers are its name for the verification code.
- **WhatsApp** states in its security whitepaper that it uses the Signal protocol, per-device identity keys since its multi-device rollout, sender keys for groups, media encrypted with a key sent in the message, and that its servers store undelivered messages for a limited time (about 30 days) and delete them after delivery. Its engineering talks over the years described Erlang servers each holding very large numbers of connections.
- **Apple iMessage** encrypts per device too and publishes a security guide; it has added post-quantum key exchange (PQ3).
- **Facebook Messenger** moved to default end-to-end encryption for personal chats in 2023 and described a "Labyrinth" protocol for encrypted history across devices.
- **APNs and FCM** carry the wake-ups; both encourage collapse keys and small payloads, and a content-free wake-up is a common choice for private messengers.

None of these companies' internal designs are claimed here; the numbers in this lesson come from its own code and stated assumptions.

## Trade-offs

| Choice | Gain | Cost |
|---|---|---|
| End-to-end encryption | the operator cannot read, leak or be compelled to hand over content | no server-side search, spam filtering on content, or easy backups; every feature that needs content moves to the client |
| Per-device keys (not one key per account copied to devices) | a stolen laptop can be unlinked; no key copying between devices | one ciphertext per device; history sync needs its own encrypted channel |
| Sender keys for groups | 1 encryption and about 240 bytes of ciphertext per message, any group size (plus the list of recipient devices) | weaker post-compromise security (a symmetric chain, no DH ratchet); every removal of a member or a device rotates everyone's keys |
| Store-and-forward, delete on ack | the server forgets the ciphertext; storage is small (0.2 TB at 1x) | no history on a new device unless another device sends it; lost phone = lost history without a backup |
| Server sequence per conversation | one order everyone agrees on, gaps are detectable | one sequencer per conversation (a hot group is a hot key); clock time is shown but not used for order |
| Fan-out on write to inboxes | a reconnecting device reads one queue | a 1,024 member group writes about 1,434 entries per message (pointers, not bodies) |
| Long poll here, sockets in production | works through any proxy, easy to test | a parked request per device; a real client holds one socket for everything |
| Content-free push | Apple and Google never see sender or text | the phone must connect to fetch, which costs a round trip and battery |
| 409 on a stale device list | the sender always encrypts for exactly the current devices | a retry when someone links a device; a hot user with many devices causes retries for everyone writing to them |

## Back-of-the-envelope numbers

At 1x (20 million daily users, assumptions in [src/capacity.js](src/capacity.js)):
- 20 M x 40 = 800 M messages a day = 9,259/s on average; x3 at the daily peak = 27,778/s; x3 at New Year = 83,333/s.
- Each message becomes about 6 device copies plus 0.9 receipts per copy: 83,333 x 6 x 1.9 = 950,000 inbox writes/s at New Year. Inbox writes, not message bytes, are the bottleneck.
- Connections: 28 M devices x 35% connected = 9.8 M sockets; at 500,000 per gateway with 1.3x headroom, 26 gateways; at 20 KB per connection, 0.2 TB of gateway memory.
- A zone loss drops one third: 3.3 M reconnects; at 5,000 handshakes/s per gateway, at least 38 s even with perfect jitter. Plan the backoff cap around it.
- Inbox: 30% of copies wait about 3 hours: about 180 M entries waiting, 0.2 TB with 3x replication. Tiny, because delivered messages are deleted.
- Media: 10% of messages carry 150 KB: 12 TB a day, 1.1 PB kept for 30 days with 3x replication. Media dominates storage and bandwidth (3 Gbit/s upload at peak vs 0.4 Gbit/s for messages).

## Failure modes

- **A device is offline for days.** Entries wait (30 day TTL), Push wakes it (coalesced, at most once an hour while messages keep coming). After the TTL the entries are gone; the sender's message stays "sent", not "delivered". A sender key that expired with them is distributed again with the sender's next message; group messages sent in between stay unreadable for that device.
- **A lost ack or a lost send response.** Duplicates on one side; both are deduped (client message id on the server, delivered set on the device).
- **A device list changes mid-send.** 409 with `missing` and `extra` (and `members` for a group); the client verifies the new signed list and retries.
- **Two devices start a session at once.** Crossed first messages; the older-session archive makes both decrypt.
- **The one-time pre-key stock runs out** (a popular account, or someone draining it). Bundles fall back to the signed pre-key; the device sees the server's stock with its next poll and tops up.
- **A gateway dies.** Its connections drop; the registry lease clears them; devices reconnect with jitter; entries wait in the inbox meanwhile, so nothing is lost.
- **A reconnect storm.** Handshake budget plus refusal cost; fixed retries can go metastable; full jitter recovers.
- **A malicious or compromised server.** It can drop, delay or replay ciphertext and see metadata (who talks to whom, when, sizes). It cannot read content, add a device without the account key's signature, bring back an unlinked one with an older list, or forge a member's group message (sender key signatures). Two limits: for a contact whose safety number was never compared, a server that swaps the account key can read what follows, and all the client does is warn; and the server keeps the member list of a group, so it could add a member who reads what follows; every client shows the change in the chat.
- **A stolen phone.** Forward secrecy protects past messages; break-in recovery after two turns in 1:1 chats; unlink the device from another one, which also makes every contact replace the group keys it held.
- **A removed group member keeps the old sender keys.** Rotation on removal; the old keys read nothing new.
- **A contact sends garbage.** The server cannot look inside, so any user can send bytes that are no message. The device notes a failed message, acks it and goes on with the rest of its inbox.

## Going deeper: running it at scale

![Scaling](docs/scaling.png)

The picture shows the New Year's Eve load test (4 configurations), connected devices and inbox depth around a gateway crash (fixed against jittered reconnects), the capacity plan, and what changes at 10x and 100x.

### 1. Scaling and partitioning

| What | Partition key | Why | Code |
|---|---|---|---|
| Gateways | none (any device, any gateway) | connections are interchangeable; two random choices balance them | `GatewayCluster` in [src/gateway.js](src/gateway.js) |
| Connection registry | `device_id` | the inbox looks up one device | `ConnectionRegistry` |
| Sequencer | `conversation_id` | one counter per conversation; a hot group is one key | `conversations` in [src/service.js](src/service.js) |
| Inboxes | `user_id` on a hash ring with virtual nodes | all devices of a user on one shard: one lookup for a fetch, one place to move | [src/partitioning.js](src/partitioning.js), [src/inbox.js](src/inbox.js) |
| Directory | `user_id` | bundles and device lists are read by user | [src/directory.js](src/directory.js) |

- **Rebalancing inboxes.** Adding a ninth shard to eight moves 14.1% of users with the ring (ideal 11.1%) against 88.8% with `hash mod n`. The live move takes 288 of 2,000 entries along and every entry is readable after it (`InboxStore.addShard`). Here the move is one step; a real one copies, reads from both shards meanwhile, then deletes.
- **Rebalancing gateways.** Drain 10% per round with jittered reconnects (1.25 -> 1.04 max/mean in 5 rounds).
- **Hot keys.** A 1,024 member group is one sequencer key and about 1,434 entry writes per message; the shared body keeps the bytes down (refcounted, freed by the last ack). The load test includes such a group; the sequencer's max/mean load is 1.74.
- **Skew in users.** A user with many devices makes every sender do more work and more 409 retries; real products cap the number of linked devices per account.

### 2. Consistency

- **Per conversation: a total order** from the server sequence (strong, single writer per conversation). Every device of every member sees the same order; gaps are visible through `prev`.
- **Across conversations: no order.** Two chats can interleave differently on two devices; nobody can tell.
- **Client clocks are for display only.** The server timestamp is shown next to the message; the order is the seq (`bug_client_clock_ordering`).
- **Exactly once per device** = at-least-once delivery (redelivery until ack) + dedupe on both ends.
- **Receipts are eventually consistent** and unordered with respect to messages: "read" can arrive before "delivered" on a slow path, and the client keeps the strongest state.
- **Device lists and keys: read-your-writes for the owner,** signed and pinned for everyone else (trust on first use; the safety number is how you check).
- **Presence: eventual,** rounded to the minute, and private by default.

### 3. Failure handling

| Failure | How it is detected | Mitigation | Test that proves it |
|---|---|---|---|
| Lost ack (device got it, server did not hear) | entry still in the inbox on the next fetch | redeliver; device drops seq it already delivered | `bug_lost_ack_duplicates_message` |
| Lost send response | client times out | resend the same `clientMsgId`; server answers from `send_dedupe` | `bug_resend_after_lost_response_creates_second_message` |
| Stale device list at the sender | server compares the device set | 409 `{missing, extra}`; client verifies the new signed list, retries | `409 names the missing and extra devices; the client refreshes and retries` |
| Group changed, the sender has not fetched the notice | server compares the device set | the 409 names the `members`; the client encrypts for exactly them, and rotates when someone left | `bug_group_send_fails_before_the_member_notice_arrives` |
| Connection lost while the inbox is being handled | the call throws | what was handled is acked, the rest stays in the inbox; nothing is half delivered | `bug_connection_lost_at_first_contact_loses_the_message`, `bug_lost_history_download_blocks_the_new_device` |
| Send whose answer never came | the client gave up after 5 tries | the device lets go of the gap once its inbox has nothing that fills it; a later retry finds its place, and does not count as having delivered a sender key | `bug_unanswered_send_blocks_the_conversation`, `bug_late_retry_counts_a_new_device_as_supplied` |
| Gateway crash | lease expiry; parked polls end with 503 | registry drops its devices; clients reconnect with full jitter; entries wait | `a gateway crash ends parked polls with 503 ...`, load test crash configs |
| Late disconnect from a dead gateway | epoch older than the current one | fenced unregister: ignored | `bug_stale_disconnect_unregisters_reconnected_device` |
| Gateway back before its lease ran out | epoch newer than at the crash | the lease drops only the connections of the crash | `bug_expired_lease_drops_devices_of_a_restarted_gateway` |
| Phone changes networks while a poll waits | a second poll of the same device | the newer poll ends the older one | `a second poll of a device ends the first one ...` |
| APNs or FCM loses a wake-up | the device does not connect | a pending wake-up counts for an hour | `bug_lost_push_is_never_repeated` |
| Reconnect storm | `gateway_handshakes_rejected_total` (stays 0 in `make run`, which sets no budget) | handshake budget, cheap refusals, client full jitter | `bug_fixed_reconnect_storm_never_recovers` |
| Crossed first messages | decrypt fails with the current session | try archived sessions, promote the one that works | `bug_crossed_first_messages_break_decryption` |
| Session replaced during a slow bundle fetch | session appeared while awaiting | re-check after the await; keep the existing session | `bug_session_overwritten_while_fetching_bundle` |
| One-time pre-key handed out twice | (would be a replay risk) | atomic pop; fallback to the signed pre-key when empty; registering again does not refill the stock | `bug_one_time_prekey_served_twice`, `bug_repeated_registration_serves_a_prekey_twice` |
| Garbage names a one-time pre-key | the first message does not open | the key is deleted only after a message opened | `bug_garbage_first_message_burns_one_time_prekeys` |
| Server adds a ghost device | device not on the signed list | encrypt only to signed devices | `bug_ghost_device_accepted_without_signed_list` |
| Server brings back an unlinked device | list version lower than the known one | keep the newer list | `bug_replayed_device_list_brings_back_an_unlinked_device` |
| Stranger registers as an existing user | new account key, or a copy of the public list | 403 without a token of that user, 409 without the device's own signature | `bug_stranger_takes_over_a_user`, `bug_public_device_list_buys_a_token` |
| Removed member keeps reading | (silent) | rotate every sender key on removal, of a member or of a device | `bug_removed_member_reads_new_group_messages_without_rotation`, `bug_unlinked_device_reads_new_group_messages` |
| Undelivered copy expires (timer or TTL) | `inbox_entries_expired_total` | relink the next entry past the gap (`expiredBefore`); a sender key in the expired copy is kept | `bug_expired_entry_blocks_later_messages`, `bug_several_expired_entries_block_later_messages`, `bug_expired_message_takes_the_sender_key_with_it` |
| Content leaks into push or logs | tests read every payload and log line | content-free wake-ups; allow-listed log fields | `bug_push_payload_leaks_content`, `bug_logs_contain_message_text` |
| Tampered ciphertext or blob | AES-GCM tag fails | reject; session rolled back and still usable | `a tampered ciphertext fails and leaves the session usable` |

### 4. Observability

Metrics at `GET /metrics` (Prometheus text, [src/observability.js](src/observability.js)): `messages_accepted_total`, `messages_deduped_total`, `send_device_mismatch_total` (409s), `inbox_entries_written_total{type}`, `inbox_entries_acked_total`, `inbox_entries_expired_total`, `inbox_entries`, `inbox_entries_by_shard{shard}`, `inbox_body_bytes`, `deliveries_live_total`, `push_wakeups_total`, `push_wakeups_coalesced_total`, `receipts_routed_total`, `gateway_connections{gateway}`, `gateway_up{gateway}`, `gateway_handshakes_rejected_total{gateway}`, `connection_registry_entries`, `registry_stale_unregister_total`, `prekey_bundles_served_total`, `prekey_fallback_total`, `devices_registered`, `media_bytes_stored`, `message_upload_bytes_total`, the histogram `message_delivery_seconds{online}` (server accept to device ack, per copy, p50/p95/p99; `online="true"` when the device was connected at accept, so phones that were off for hours do not hide a slow service), `http_requests_total{route,status}` and `http_request_duration_seconds{route}` (long polls excluded).

Logs: one JSON line per request with `requestId` (from `X-Request-ID` or generated), route, status, duration, and a few ids and counts. Fields go through an allow list ([src/log.js](src/log.js)): no message text, ciphertext, keys or tokens, ever. `/health` and `/metrics` are not logged. A test reads every log line of the real HTTP load test and finds no plaintext.

```json
{"ts":"2026-12-18T03:57:53.356Z","level":"info","msg":"request","service":"messenger","requestId":"smoke-smoke_a_dfbebe-4","method":"POST","route":"messages_send","status":200,"ms":1.74,"deviceId":"smoke_a_dfbebe.00c70149","conversationId":"dm:smoke_a_dfbebe:smoke_b_dfbebe","clientMsgId":"smoke_a_dfbebe.00c70149-1","seq":1,"deduped":false,"recipients":1}
```

SLIs and SLOs:

| SLI | SLO |
|---|---|
| Delivery latency to an online device (`message_delivery_seconds{online="true"}`) | p99 < 500 ms, p50 < 200 ms |
| Send success (2xx and 409 that succeed on retry, over all sends) | 99.95% over 30 days |
| Messages delivered within the TTL (acked / written, excluding expired timers) | 99.999% |
| Reconnect time after a gateway loss | p99 < 60 s |
| Plaintext found in storage, push or logs | 0 (a test, not a metric) |

Alerts I would page on:
- `message_delivery_seconds{online="true"}` p99 > 1 s for 5 minutes.
- `inbox_entries` growing for 15 minutes while `messages_accepted_total` is flat (devices not draining: gateways or push broken).
- `gateway_up == 0` for any gateway, or `gateway_handshakes_rejected_total` rate > 10x normal for 2 minutes (a storm).
- `send_device_mismatch_total` / sends > 5% (a client bug looping on 409).
- `prekey_fallback_total` rate rising (pre-key stocks draining: abuse or clients not topping up).
- `push_wakeups_total` drops to zero while devices are offline (APNs or FCM credentials).

### 5. Load test

`make load-test` runs (a) a deterministic New Year's Eve simulation on a virtual clock that drives the real server, inbox and gateway code and the client's delivery buffer; the message bodies are opaque bytes of realistic size, and (b) a short real HTTP run on 127.0.0.1 with real devices and real crypto.

Workload of (a): 1,500 users with 2,079 devices (1.39 per user), 150 groups, one of them a hot one with 1,024 members, 55% of messages to groups; 10 messages/s, then 80/s from midnight (t = 30 s) for 60 s, decaying over 90 s, sends end at 240 s; 65% of devices online at the start, the others come online during the first 8 minutes and stay (three in four of them sooner, when a push wakes them); 8 gateways with a scaled handshake budget of 3/s each; 8 sequencer and 8 inbox shards; 0.5% of send responses and 1% of acks lost; the crash configurations lose gw-0 at 45 s. "Online" latency is from pressing send to the device, for devices that were connected when the server accepted the message; "all" includes phones that were off for minutes.

| config | delivered | out of order | dups dropped | online p50/p95/p99 ms | all p50 / p99 | encryptions/msg | upload MB | max inbox | delayed by crash | refused handshakes | reconnect p50 / p99 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| sender keys, healthy | 209,430/209,430 | 0 | 2101 | 112/350/414 | 117 ms / 337.8 s | 1.9 | 11.37 | 15373 | - | 1057 | - |
| pairwise group fan-out | 210,237/210,237 | 0 | 2149 | 166/1099/1184 | 173 ms / 338.3 s | 20.6 | 33.64 | 15613 | - | 890 | - |
| gateway crash, fixed 1 s reconnect | 206,209/206,209 | 0 | 2033 | 112/358/1604 | 120 ms / 338.7 s | 2.1 | 11.65 | 24972 | 10,419, p99 85.7 s | 16604 | 54 / 92 s |
| gateway crash, full-jitter reconnect | 210,252/210,252 | 0 | 2236 | 113/361/1573 | 119 ms / 338.1 s | 2.1 | 11.77 | 14962 | 3,486, p99 37.8 s | 2079 | 17.8 / 43.4 s |

What it shows: every copy is delivered exactly once and in order in every configuration; pairwise group fan-out is 11x the encryptions and 3x the upload and pushes the online p99 past one second (the sender's uplink is the bottleneck); with a gateway crash, fixed reconnects refuse 8x more handshakes and leave messages waiting 2.3x longer than full jitter. The golden test checks these claims.

(b) Real HTTP run, sample (numbers depend on the machine; only correctness is checked): 24 users with 32 devices (every third user has a laptop), 3 groups, 640 messages including 60 encrypted photos, long polls through 4 gateways, gw-1 crashed 40% of the way through and restarted.

| users | devices | messages | deliveries | sends/s | send p50 ms | send p99 ms | end-to-end p50 ms | p95 ms | p99 ms | dropped by crash | crossed sessions |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 24 | 32 | 640 | 2116 | 221.8 | 70.1 | 748.5 | 169 | 542 | 921 | 8 | 84 |

The run checks: every delivery arrived exactly once and in server order on every device; no inbox write, media blob or log line contains the plaintext marker; the inboxes are empty at the end; `/metrics` adds up. It was run 10 times in a row with no failure. Writing it found two real bugs the unit tests had missed: crossed first messages (two devices starting sessions at the same time) and a session overwritten during a slow bundle fetch. Both now have regression tests.

### 6. Capacity planning

All assumptions are in [src/capacity.js](src/capacity.js) and the result in `capacity.json`.

| | 1x | 10x | 100x |
|---|---|---|---|
| daily users | 20 M | 200 M | 2,000 M |
| messages per day | 0.8 B | 8 B | 80 B |
| average / daily peak msg/s | 9,259 / 27,778 | 92,593 / 277,778 | 925,926 / 2,777,778 |
| New Year msg/s | 83,333 | 833,333 | 8,333,333 |
| inbox writes/s at New Year | 950,000 | 9,500,000 | 95,000,000 |
| connections | 9.8 M | 98 M | 980 M |
| gateways (500k each, 1.3x headroom) | 26 | 255 | 2,548 |
| gateway memory | 0.2 TB | 2 TB | 19.6 TB |
| reconnects on a zone loss | 3.3 M | 32.7 M | 326.7 M |
| inbox storage (x3) | 0.2 TB | 1.6 TB | 16.2 TB |
| media per day / kept 30 days (x3) | 12 TB / 1.1 PB | 120 TB / 10.8 PB | 1,200 TB / 108 PB |
| media upload at peak | 3 Gbit/s | 33 Gbit/s | 333 Gbit/s |
| sequencer / inbox shards | 8 / 32 | 64 / 256 | 512 / 2,048 |

### What changes at 10x and 100x

- **10x (200 M daily users).** Gateways become regional pools with their own registries; the connection registry is its own sharded service with leases per gateway. Inbox shards go to 256, so rebalancing becomes routine: move one shard at a time with the ring. Media moves behind a CDN with per-region buckets. Push needs a batching tier in front of APNs and FCM.
- **100x (2 billion, the order of the largest messengers).** One global system becomes many cells: each cell has its own gateways, sequencers and inboxes for a slice of users, and a router forwards cross-cell sends. Groups that span cells write to each cell once. A zone loss is 327 M reconnects, so the backoff cap, handshake budgets and connection draining are planned like a launch. Per-device fan-out makes large groups expensive enough to cap (around a thousand members is common), and features like channels or communities use a different, broadcast design. Key servers need key transparency (an auditable log of identity keys) so a server cannot quietly swap one.

## API

```
POST /v1/devices                   register a device {deviceList, deviceId, signedPreKey, oneTimePreKeys, proof}
                                   (a new account key for an existing user: with the token of one of their devices)
PUT  /v1/devices/list              primary posts a new signed device list (unlink)
GET  /v1/users/{userId}/devices    the signed device list
GET  /v1/keys/{userId}?devices=    pre-key bundles (pops one one-time pre-key per device)
POST /v1/keys/prekeys              top up one-time pre-keys
POST /v1/messages                  {conversationId, clientMsgId, shared?, devices: [{deviceId, body?}], ttlSec?}
                                   200 {seq, prev, serverTs, deduped}; 409 {missing, extra, members?}
POST /v1/messages/direct           {toDevice, body} to one of your own devices (history sync)
GET  /v1/inbox?max=&wait=          long poll: entries oldest first, or wait up to `wait` ms (max 30 s)
POST /v1/inbox/ack                 {ids} deletes them (and makes "delivered" receipts)
POST /v1/receipts                  {conversationId, seqs} read receipts
POST /v1/media                     ciphertext bytes -> {blobId, size, sha256}
GET  /v1/media/{blobId}            the ciphertext
POST /v1/groups                    {groupId, members}
POST /v1/groups/{groupId}/members  {add, remove}
PUT  /v1/settings                  {lastSeen: everyone|contacts|nobody, readReceipts: bool}
PUT  /v1/contacts                  {contacts: [userId]}
GET  /v1/presence/{userId}         what you may see of their online / last seen
GET  /health, GET /metrics
POST /admin/gateways/{id}/crash|restart   (X-Admin-Token) plays a gateway crash
```

Errors are `{"error": "..."}` with 400, 401, 403, 404, 405, 409, 413 or 503. Every response carries `X-Request-ID`.

## How to run

Node.js 22, no dependencies (`npm install` is not needed).

```bash
cd system-design/full-systems/messaging-app
make test        # unit, integration (real HTTP on port 0) and regression tests, about 30 s
make run         # the server on http://127.0.0.1:18147 (LOG=1 prints JSON logs)
make run-all     # the six worked examples, then a real smoke test against a server on 18147
make load-test   # the virtual-clock New Year simulation + a real HTTP run, about 25 s
make golden      # rewrite tests/regression/golden/*.json (only after an intended change)
```

`make run-all` refuses to start if something already answers on port 18147. Its smoke check registers two real devices (keys made on the client), sends an encrypted message through `POST /v1/messages`, receives it with a long poll on `GET /v1/inbox`, checks the "delivered" receipt and `GET /metrics`.

The API needs keys made on a device, so `curl` alone cannot send a message; `node scripts/smoke.js http://127.0.0.1:18147` is the client. With `make run` in another terminal:

```bash
curl -s localhost:18147/health
# {"status":"ok","gateways":{"gw-0":0,"gw-1":0,"gw-2":0,"gw-3":0},"inboxShards":4,"inboxEntries":0,"devices":0}

node scripts/smoke.js http://127.0.0.1:18147
# OK: http://127.0.0.1:18147/health answered; two devices registered, an encrypted message (seq 1) went through
#     POST /v1/messages and a long poll on GET /v1/inbox, its receipt reads "delivered", and GET /metrics counts it

curl -s -i -X POST localhost:18147/v1/messages -d '{}'
# HTTP/1.1 401 Unauthorized
# x-request-id: 6f38beed-cf21-4fcf-b1d1-f49b88626747
# {"error":"unknown or revoked token"}

curl -s -X POST localhost:18147/admin/gateways/gw-1/crash -H 'X-Admin-Token: dev-admin-token'
# {"gateway":"gw-1","dropped":1}
curl -s -X POST localhost:18147/admin/gateways/gw-1/restart -H 'X-Admin-Token: dev-admin-token'
# {"gateway":"gw-1","alive":true}

curl -s localhost:18147/metrics | grep -E '^(messages_accepted_total|inbox_entries |push_wakeups_total|message_delivery_seconds_count)'
# inbox_entries 0
# message_delivery_seconds_count{online="true"} 1
# messages_accepted_total 1
# push_wakeups_total 1
```

## Tests

135 tests. The unit and regression tests are deterministic (virtual clock, seeded randomness); the HTTP tests bind port 0, run on real timers and random keys, and check only correctness.

- `tests/unit/crypto.test.js`: X25519, Ed25519, AES-GCM, device lists (signed, but malformed ones too), one-time pre-keys, safety numbers.
- `tests/unit/session.test.js`: X3DH (with and without a one-time pre-key, bad signature, replay), double ratchet (out of order, no double decrypt, tamper, forward secrecy, break-in recovery after two turns), sender keys (rotation, late join, forged signature, bounded memory).
- `tests/unit/storage.test.js`: delivery buffer, inbox store (ack, shared bodies, TTL, adding a shard), hash ring, push, presence, media.
- `tests/unit/gateway.test.js`: registry epochs and leases, routing, handshake budget, two random choices and drain, backoff policies, the log allow list.
- `tests/unit/messenger.test.js`: the send contract, store-and-forward and receipts, what the server keeps and for how long, multi-device and trust, groups, media, timers, lost requests, plus a randomised exactly-once-in-order test (15 seeds; requests, answers and acks get lost and copies expire).
- `tests/unit/simulation.test.js`: a small version of the load simulation (deterministic, all delivered, pairwise costs about 9x), the capacity plan, `/metrics`.
- `tests/integration/http.test.js`: the real HTTP API (auth, long poll and two at once, 409, malformed and oversized input, taking over a user, media, presence, gateway crash and 503, metrics, logs without content).
- `tests/integration/load.test.js`: a small real HTTP load run (12 devices, 72 messages, a gateway crash): exactly once, in order, no plaintext anywhere.
- `tests/regression/golden.test.js`: the six worked examples and the load simulation match their golden files; the README's claims hold in the golden numbers.
- `tests/regression/bugs.test.js`: 41 named bug regressions (`bug_stale_disconnect_unregisters_reconnected_device`, `bug_removed_member_reads_new_group_messages_without_rotation`, `bug_crossed_first_messages_break_decryption`, `bug_session_overwritten_while_fetching_bundle`, `bug_one_time_prekey_served_twice`, `bug_ghost_device_accepted_without_signed_list`, `bug_client_clock_ordering`, `bug_lost_ack_duplicates_message`, `bug_resend_after_lost_response_creates_second_message`, `bug_expired_entry_blocks_later_messages`, `bug_several_expired_entries_block_later_messages`, `bug_own_message_behind_expired_entry_blocks_the_conversation`, `bug_unanswered_send_blocks_the_conversation`, `bug_expired_message_takes_the_sender_key_with_it`, `bug_sender_key_expired_after_30_days_is_never_sent_again`, `bug_late_retry_counts_a_new_device_as_supplied`, `bug_connection_lost_at_first_contact_loses_the_message`, `bug_lost_history_download_blocks_the_new_device`, `bug_expired_history_blob_blocks_the_new_device`, `bug_malformed_body_stops_the_inbox`, `bug_garbage_first_message_burns_one_time_prekeys`, `bug_drained_prekeys_are_never_topped_up`, `bug_unlinked_device_reads_new_group_messages`, `bug_replayed_device_list_brings_back_an_unlinked_device`, `bug_message_shown_in_another_conversation`, `bug_added_member_cannot_send`, `bug_group_send_fails_before_the_member_notice_arrives`, `bug_second_group_send_overtakes_the_first`, `bug_message_drained_by_our_own_send_is_not_returned`, `bug_expired_lease_drops_devices_of_a_restarted_gateway`, `bug_lost_push_is_never_repeated`, `bug_public_device_list_buys_a_token`, `bug_repeated_registration_serves_a_prekey_twice`, `bug_stranger_takes_over_a_user`, `bug_member_with_a_broken_prekey_stops_the_group`, `bug_listed_but_unregistered_device_stops_every_send`, `bug_retried_link_lists_the_device_twice`, `bug_lost_read_receipt_is_never_sent_again`, `bug_fixed_reconnect_storm_never_recovers`, `bug_push_payload_leaks_content`, `bug_logs_contain_message_text`).

## Further reading

- Signal: "The X3DH Key Agreement Protocol", "The Double Ratchet Algorithm", "The Sesame Algorithm" and "The PQXDH Key Agreement Protocol" (signal.org/docs).
- WhatsApp Encryption Overview (security whitepaper), and the WhatsApp engineering posts on multi-device.
- Apple Platform Security guide (iMessage), and "iMessage with PQ3".
- Meta, "Building end-to-end security for Messenger" and the Labyrinth protocol whitepaper.
- Marc Brooker, "Exponential Backoff And Jitter" (AWS Architecture Blog), and "Metastable Failures in Distributed Systems" (Bronson et al., HotOS 2021).
- Cohn-Gordon et al., "A Formal Security Analysis of the Signal Messaging Protocol" (2017).
- In this repo: [../../chat-app/](../../chat-app/), [../../notification-service/](../../notification-service/), [../../messaging/exactly-once/](../../messaging/exactly-once/), [../../scalability/sticky-sessions/](../../scalability/sticky-sessions/), [../../unique-id-generator/](../../unique-id-generator/), [../photo-feed/](../photo-feed/), and the repo root [../../../](../../../).
