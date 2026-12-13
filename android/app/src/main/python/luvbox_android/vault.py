"""Login protection for the engine, backed by the phone's key store.

The engine asks its host to protect and unprotect the saved login. Here the
work is done by the app's key-store object, whose key never leaves the
device's secure hardware. The engine's ``entropy`` is bound to the data as
its context, so data protected for one purpose cannot be opened for another.
"""

from __future__ import annotations


def make_protector(key_store):
    """Return the engine hook for ``key_store`` (``protect``/``unprotect``)."""

    def protect_secret(data, *, protect, entropy):
        action = key_store.protect if protect else key_store.unprotect
        try:
            return bytes(action(bytes(data), bytes(entropy)))
        except Exception:
            # No detail: the engine turns this into its own fixed message.
            raise ValueError() from None

    return protect_secret
