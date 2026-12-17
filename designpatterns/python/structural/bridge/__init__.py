"""Bridge pattern: remotes (abstraction) that drive any device (implementation).

Author: Animesh Kumar Dubey
"""

from structural.bridge.remote import VOLUME_STEP, AdvancedRemote, BasicRemote, Device, Radio, Tv

__all__ = ["VOLUME_STEP", "AdvancedRemote", "BasicRemote", "Device", "Radio", "Tv"]
