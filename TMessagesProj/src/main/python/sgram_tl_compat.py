"""sGram: совместимость плагинов со схемой Telegram 13.5+.

Классы TLRPC.* / TL_*.* переехали в org.telegram.tlgen.TLGen_* / TLMethod_*. Старые имена (импорт, jclass,
TLRPC.X) ведут на новые классы. Карта — assets/sgram/tlmap.txt (та же, что у SgramTlCompat).
"""

import builtins

import java

_jclass = java.jclass
_import = builtins.__import__
_NEW = "org.telegram.tlgen."
_TGNET = "org.telegram.tgnet"
_map = {}
_proxies = {}


def _load():
    text = str(_jclass("org.telegram.messenger.SgramTlCompat").mapText())
    for line in text.split("\n"):
        p = line.split("\t")
        if len(p) == 2:
            _map[p[0]] = p[1]


def _outer(name):
    """'org.telegram.tgnet[.tl].TLRPC$X' (или через точку) -> 'TLRPC.X'"""
    if not isinstance(name, str) or not name.startswith(_TGNET + "."):
        return None
    s = name[len(_TGNET) + 1:]
    if s.startswith("tl."):
        s = s[3:]
    return s.replace("$", ".")


def jclass(name):
    try:
        return _jclass(name)
    except Exception:
        new = _map.get(_outer(name) or "")
        if new is None:
            raise
        return _jclass(_NEW + new)


class _Outer:
    """TLRPC, TL_stories…: вложенный класс, а если его больше нет — его замена."""

    def __init__(self, name, cls):
        self.__dict__["_name"] = name
        self.__dict__["_cls"] = cls

    def __getattr__(self, attr):
        cls = self.__dict__["_cls"]
        if cls is not None:
            try:
                return getattr(cls, attr)
            except AttributeError:
                pass
        new = _map.get(self.__dict__["_name"] + "." + attr)
        if new is None:
            raise AttributeError("%s.%s" % (self.__dict__["_name"], attr))
        value = _jclass(_NEW + new)
        self.__dict__[attr] = value
        return value


def _proxy(package, name):
    key = package + "." + name
    if key not in _proxies:
        try:
            cls = _jclass(key)
        except Exception:
            cls = None
        _proxies[key] = _Outer(name, cls)
    return _proxies[key]


class _Names:
    pass


def _is_outer(name):
    return name == "TLRPC" or name.startswith("TL_")


def _import_compat(name, globals=None, locals=None, fromlist=(), level=0):
    if level or not fromlist or not name.startswith(_TGNET) or "*" in fromlist:
        return _import(name, globals, locals, fromlist, level)
    last = name.rsplit(".", 1)[-1]
    out = _Names()
    for n in fromlist:
        if _is_outer(last):  # from org.telegram.tgnet.TLRPC import TL_message
            value = getattr(_proxy(name.rsplit(".", 1)[0], last), n)
        elif _is_outer(n):
            value = _proxy(name, n)
            if value.__dict__["_cls"] is None and not any(k.startswith(n + ".") for k in _map):
                raise ImportError("cannot import name '%s' from '%s'" % (n, name))
        else:
            value = getattr(_import(name, globals, locals, (n,), 0), n)
        setattr(out, n, value)
    return out


def install():
    _load()
    java.jclass = jclass
    builtins.__import__ = _import_compat
