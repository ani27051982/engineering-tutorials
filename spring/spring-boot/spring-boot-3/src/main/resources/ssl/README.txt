TEST-ONLY TLS MATERIAL - Author: Animesh Kumar Dubey

catalog-server.crt / catalog-server.key form a self-signed certificate for CN=localhost
(SAN DNS:localhost, IP:127.0.0.1), valid for 100 years, generated with:

  openssl req -x509 -newkey rsa:2048 -nodes -keyout catalog-server.key -out catalog-server.crt \
    -days 36500 -subj "/CN=localhost/O=Spring Boot Tutorial (test only)" \
    -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"

It exists only so the SSL-bundle example and its tests can run offline. It protects nothing:
never use it (or any key committed to a repository) for a real server.
