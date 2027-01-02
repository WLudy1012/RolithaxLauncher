import ctypes
import json
import os
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
dll_dir = Path(os.environ.get(
    "ROLITHAX_CORE_DLL_DIR",
    Path(__file__).resolve().parents[2] / "shared" / "build" / "bin" / "mingwX64" / "debugShared",
))
os.add_dll_directory(str(dll_dir))
lib = ctypes.CDLL(str(dll_dir / "rolithax_core.dll"))
lib.rolithax_session_open.argtypes = [ctypes.c_char_p, ctypes.POINTER(ctypes.c_void_p)]
lib.rolithax_session_open.restype = ctypes.c_void_p
lib.rolithax_session_call.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_char_p]
lib.rolithax_session_call.restype = ctypes.c_void_p
lib.rolithax_session_close.argtypes = [ctypes.c_void_p]
lib.rolithax_session_close.restype = None
lib.rolithax_string_free.argtypes = [ctypes.c_void_p]
lib.rolithax_string_free.restype = None

error = ctypes.c_void_p()
config = dict(baseUrl="http://127.0.0.1:9", apiKey="", allowHttp=True)
session = lib.rolithax_session_open(json.dumps(config).encode(), ctypes.byref(error))
assert session, "open failed"


def read(pointer):
    assert pointer, "missing response"
    try:
        return json.loads(ctypes.string_at(pointer))
    finally:
        lib.rolithax_string_free(pointer)


def raw(operation, **args):
    return read(lib.rolithax_session_call(session, operation.encode(), json.dumps(args, ensure_ascii=False).encode()))


def call(operation, **args):
    reply = raw(operation, **args)
    assert reply["ok"], reply
    return reply["data"]


def probe_paging(provider):
    offsets = None
    ids = set()
    keys = set()
    sources = set()
    for number in range(1, 4):
        page = call("resourceSearchPage", query="", type="mod", providerId=provider,
                    serverOnly=True, offsets=offsets)
        previous = len(ids)
        projects = page["projects"]
        assert len({p["mergeKey"] for p in projects}) == len(projects)
        for project in projects:
            identity = project["providerId"], project["id"]
            if identity not in ids and project["mergeKey"] not in keys:
                ids.add(identity)
                keys.add(project["mergeKey"])
                sources.add(identity[0])
        assert len(ids) > previous, (provider, number, page["unavailable"])
        next_offsets = page["nextOffsets"]
        for source, offset in next_offsets.items():
            assert offsets is None or source in offsets
            before = (offsets or {}).get(source, 0)
            assert offset == before if source in page["unavailable"] else offset > before
        print(provider, number, "unique", len(ids), "next", next_offsets, "retry", page["unavailable"], flush=True)
        assert next_offsets, "Unexpected end of unfiltered mod search"
        offsets = next_offsets
    assert len(ids) > 22 and sources == {"modrinth", "curseforge"}, (len(ids), sources)


try:
    if "--paging-only" in sys.argv:
        for source in ("all", "mcim"):
            probe_paging(source)
        sys.exit(0)
    projects = call("resourceSearch", query="lithium", type="mod", gameVersion="1.21.1", loader="fabric", providerId="modrinth")
    print("search count", len(projects))
    if projects:
        p = projects[0]
        print("first keys", sorted(p.keys()))
        print("first", p["id"], p["title"], p["name"], p["providerId"], p["slug"], p["type"], p["serverCompatible"], p["description"][:80])
        detail = call("resourceDetail", projectId=p["id"], providerId=p["providerId"], typeHint=p["type"], title=p["title"],
                      name=p["name"], summary=p["summary"], description=p["description"], author=p["author"], slug=p["slug"],
                      iconUrl=p["iconUrl"], downloads=p["downloads"], updatedAt=p["updatedAt"], loaders=p["loaders"],
                      gameVersions=p["gameVersions"], serverCompatible=p["serverCompatible"], clientCompatible=p["clientCompatible"])
        print("detail keys", sorted(detail.keys()), "desc len", len(detail["description"]), "type", detail["type"], "title", detail["title"])
        resolution = call("resourceResolve", gameVersion="1.21.1", loader="fabric", items=[
            dict(projectId=p["id"], providerId=p["providerId"], type=p["type"], title=p["title"], summary=p["summary"],
                 author=p["author"], slug=p["slug"], iconUrl=p["iconUrl"], serverCompatible=p["serverCompatible"]),
        ])
        print("resolve blocked", resolution["blocked"], "entries", len(resolution["entries"]), "issues", len(resolution["issues"]))
        if resolution["entries"]:
            print("entry keys", sorted(resolution["entries"][0].keys()))
            print("entry first", resolution["entries"][0])
        print("issue sample", resolution["issues"][:4])
    try:
        cf_projects = call("resourceSearch", query="jei", type="mod", gameVersion="1.21.1", loader="neoforge", providerId="curseforge")
        print("cf count", len(cf_projects))
        if cf_projects:
            p2 = cf_projects[0]
            print("cf first", p2["id"], p2["title"], p2["providerId"], p2["slug"], p2["type"], p2["serverCompatible"])
            detail2 = call("resourceDetail", projectId=p2["id"], providerId=p2["providerId"], typeHint=p2["type"], title=p2["title"],
                           name=p2["name"], summary=p2["summary"], description=p2["description"], author=p2["author"], slug=p2["slug"],
                           iconUrl=p2["iconUrl"], downloads=p2["downloads"], updatedAt=p2["updatedAt"], loaders=p2["loaders"],
                           gameVersions=p2["gameVersions"], serverCompatible=p2["serverCompatible"], clientCompatible=p2["clientCompatible"])
            print("cf detail desc len", len(detail2["description"]), "provider", detail2["providerId"], "type", detail2["type"])
            res2 = call("resourceResolve", gameVersion="1.21.1", loader="neoforge", items=[
                dict(projectId=p2["id"], providerId=p2["providerId"], type=p2["type"], title=p2["title"], summary=p2["summary"],
                     author=p2["author"], slug=p2["slug"], iconUrl=p2["iconUrl"], serverCompatible=p2["serverCompatible"]),
            ])
            print("cf resolve blocked", res2["blocked"], "entries", len(res2["entries"]), "issues", len(res2["issues"]))
            print("cf entry", res2["entries"][0] if res2["entries"] else None)
            print("cf issues", res2["issues"][:4])
    except AssertionError as error:
        print("cf probe failed", str(error)[:600])
finally:
    lib.rolithax_session_close(session)
