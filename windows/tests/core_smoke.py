import base64
import ctypes
import hashlib
import json
import struct
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit


KEY = "smoke-fixture-key"
LOG = "控制台连接成功"
PAPER_LOG = "There are 2 of a max of 20 players online: Steve, Alex"
FILE = "motd=测试服\n".encode()
HUB = "/api/hubs/instanceControlHub"
CREATION_HUB = "/api/hubs/creationProgressHub"
SCHEMA = "/api/plugin/mslx-plugin-rolithax/schema"
COMMAND = threading.Event()
RAW_COMMAND = threading.Event()
ACTION = threading.Event()
REDIRECTED = threading.Event()
TASK = threading.Event()
MCSL_COMMAND = threading.Event()
RESOURCE_INSTALL = threading.Event()
RESOURCE_CANCEL = threading.Event()
RESOURCE_INSTALL_BODY = {}


class Daemon(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def reply(self, code, body, content_type="application/json", headers=()):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        for key, value in headers:
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def envelope(self, data, code=200, message="OK"):
        self.reply(code, json.dumps(dict(code=code, message=message, data=data)).encode())

    def authorized(self):
        if self.headers.get("x-api-key") == KEY:
            return True
        self.envelope(None, 401, "缺少测试凭据")
        return False

    def do_GET(self):
        url = urlsplit(self.path)
        if url.path == "/redirect-target":
            REDIRECTED.set()
            self.envelope({})
            return
        if url.path == "/api/v2" and parse_qs(url.query).get("token") == [KEY]:
            self.mcsl()
            return
        if not self.authorized():
            return
        if url.path == "/api/status":
            self.envelope(dict(version="fixture"))
        elif url.path == "/redirect/api/status":
            self.reply(302, b"", headers=(("Location", "/redirect-target"),))
        elif url.path == "/api/instance/list":
            self.envelope([dict(id=7, name="测试服", status=2)])
        elif url.path == "/api/plugin/mslx-plugin-rolithax/resources/install/fixture-install":
            self.envelope(dict(id="fixture-install", status="running", progress=40,
                               message="正在安装测试资源", installedFiles=["mods/fixture.jar"]))
        elif url.path == f"{SCHEMA}/capabilities":
            self.envelope(dict(protocolVersion=1, pluginVersion="fixture", hostPlatform="macos"))
        elif url.path == f"{SCHEMA}/instances/7/layout":
            self.envelope(dict(kind="mcdr", gameDirectory="server", pluginDirectories=["plugins"]))
        elif url.path == f"{SCHEMA}/instances/7/tasks":
            self.envelope([dict(id="fixture.status", title="测试任务", description="C ABI fixture")])
        elif url.path == "/api/files/instance/7/download" and parse_qs(url.query).get("path") == ["服务器.properties"]:
            self.reply(200, FILE, "application/octet-stream")
        elif url.path == CREATION_HUB and self.headers.get("Upgrade", "").lower() == "websocket":
            self.websocket()
            if self.read_message().get("protocol") != "json":
                return
            self.send_message({})
            track = self.read_message()
            if track.get("target") != "TrackServer" or track.get("arguments") != ["7"]:
                return
            self.send_message(dict(type=1, target="StatusUpdate", arguments=["7", "服务器创建成功！", 100]))
            self.send_message(dict(type=1, target="StatusUpdate", arguments=["8", "无关任务", -1]))
            self.rfile.read(2)
        elif url.path == HUB and parse_qs(url.query).get("id") == ["fixture-hub"] and self.headers.get("Upgrade", "").lower() == "websocket":
            self.console()
        else:
            self.envelope(None, 404)

    def do_POST(self):
        if not self.authorized():
            return
        path = urlsplit(self.path).path
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if path == "/api/plugin/mslx-plugin-rolithax/resources/install":
            RESOURCE_INSTALL_BODY.update(json.loads(body))
            self.envelope(dict(id="fixture-install", status="queued", progress=0, message="等待安装", installedFiles=[]))
            RESOURCE_INSTALL.set()
        elif path == "/api/plugin/mslx-plugin-rolithax/resources/install/fixture-install/cancel":
            RESOURCE_CANCEL.set()
            self.envelope(None)
        elif path == "/api/instance/createServer":
            request = json.loads(body)
            assert request["core"] == "paper-1.21.4.jar" and request["coreSha256"] == "a" * 64
            self.envelope(dict(serverId=7))
        elif path == "/api/instance/action":
            if json.loads(body) == dict(id=7, action="stop"):
                ACTION.set()
                self.envelope(None)
            else:
                self.envelope(None, 400)
        elif path in (f"{HUB}/negotiate", f"{CREATION_HUB}/negotiate"):
            self.reply(200, json.dumps(dict(
                connectionToken="fixture-hub",
                availableTransports=[dict(transport="WebSockets", transferFormats=["Text"])],
            )).encode())
        elif path == f"{SCHEMA}/instances/7/preflight" and json.loads(body) == dict(kind="mcdrPlugin", target="probe"):
            self.envelope(dict(status="found", version="1.2.3"))
        elif path == f"{SCHEMA}/instances/7/preflight" and json.loads(body) == dict(kind="mod", target="test_mod"):
            self.envelope(dict(status="unknown", commandProbe=dict(id="probe-" + "a" * 32,
                title="Version fixture", description="Read version")))
        elif path == f"{SCHEMA}/instances/7/preflight" and json.loads(body) == dict(kind="mod", target="test_mod", commandProbeId="probe-" + "a" * 32):
            self.envelope(dict(status="found", version="4.5.6", source="hostCommand"))
        elif path == f"{SCHEMA}/instances/7/tasks/fixture.status/run" and json.loads(body) == {}:
            TASK.set()
            self.envelope(dict(status="completed", output="测试成功", exitCode=0, truncated=False))
        else:
            self.envelope(None, 404)

    def console(self):
        self.websocket()
        if self.read_message().get("protocol") != "json":
            return
        self.send_message({})
        join = self.read_message()
        if join.get("target") == "ResumeConsole":
            self.send_message(dict(type=3, invocationId=join["invocationId"], error="Unknown hub method 'ResumeConsole'"))
            join = self.read_message()
        if join.get("target") != "JoinGroup" or join.get("arguments") != [7] or not join.get("invocationId"):
            return
        self.send_message(dict(type=3, invocationId=join["invocationId"]))
        self.send_message(dict(type=1, target="RequireEULA", arguments=[]))
        self.send_message(dict(type=1, target="ReceiveLog", arguments=[LOG]))
        for command, event in (("say 测试", RAW_COMMAND), ("list", COMMAND)):
            message = self.read_message()
            if message.get("target") != "SendCommand" or message.get("arguments") != [7, command]:
                return
            event.set()
        self.send_message(dict(type=1, target="ReceiveLog", arguments=[PAPER_LOG]))
        try:
            self.rfile.read(2)
        except OSError:
            pass

    def websocket(self):
        key = self.headers["Sec-WebSocket-Key"]
        accept = base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        self.send_response(101)
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.send_header("Sec-WebSocket-Accept", accept)
        self.end_headers()
        self.close_connection = True
        self.connection.settimeout(10)

    def mcsl(self):
        self.websocket()
        while True:
            call = self.read_message()
            if not call:
                return
            method = call.get("method")
            if method == "mcsl.instance.report.list":
                result = dict(reports={"fixture": dict(status="running", config=dict(name="MCSL fixture"))})
            elif method == "mcsl.instance.log.get":
                result = dict(logs=["MCSL 测试日志"])
            elif method == "mcsl.instance.command.send" and call.get("params") == dict(instance_id="fixture", command="say 测试"):
                MCSL_COMMAND.set()
                result = {}
            elif method == "mcsl.instance.stop" and call.get("params") == dict(instance_id="fixture"):
                result = {}
            else:
                return
            self.send_message(dict(jsonrpc="2.0", id=call["id"], result=result), separator=b"")

    def read_message(self):
        header = self.rfile.read(2)
        if len(header) != 2:
            return {}
        first, second = header
        size = second & 127
        if size == 126:
            size = struct.unpack("!H", self.rfile.read(2))[0]
        if first & 15 != 1 or not second & 128 or size > 1024:
            return {}
        mask = self.rfile.read(4)
        body = bytes(value ^ mask[i % 4] for i, value in enumerate(self.rfile.read(size)))
        return json.loads(body.rstrip(b"\x1e"))

    def send_message(self, value, separator=b"\x1e"):
        frame = json.dumps(value, ensure_ascii=False).encode() + separator
        header = bytes((0x81, len(frame))) if len(frame) < 126 else bytes((0x81, 126)) + struct.pack("!H", len(frame))
        self.wfile.write(header + frame)


def verify(library):
    lib = ctypes.CDLL(str(Path(library).resolve()))
    lib.rolithax_abi_version.restype = ctypes.c_int
    lib.rolithax_session_open.argtypes = [ctypes.c_char_p, ctypes.POINTER(ctypes.c_void_p)]
    lib.rolithax_session_open.restype = ctypes.c_void_p
    lib.rolithax_session_call.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_char_p]
    lib.rolithax_session_call.restype = ctypes.c_void_p
    lib.rolithax_session_close.argtypes = [ctypes.c_void_p]
    lib.rolithax_session_close.restype = None
    lib.rolithax_string_free.argtypes = [ctypes.c_void_p]
    lib.rolithax_string_free.restype = None

    def read(pointer):
        assert pointer, "missing bridge response"
        try:
            return json.loads(ctypes.string_at(pointer))
        finally:
            lib.rolithax_string_free(pointer)

    def encoded(value):
        return json.dumps(value, ensure_ascii=False).encode()

    assert lib.rolithax_abi_version() == 1
    error = ctypes.c_void_p()
    assert not lib.rolithax_session_open(b'{"baseUrl":"http://127.0.0.1"}', ctypes.byref(error))
    assert not read(error)["ok"]
    with ThreadingHTTPServer(("127.0.0.1", 0), Daemon) as server:
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        address = f"http://127.0.0.1:{server.server_port}"

        def open_session(path="", api_key=KEY):
            cfg = dict(baseUrl=address + path, apiKey=api_key, allowHttp=True)
            pointer = lib.rolithax_session_open(encoded(cfg), ctypes.byref(error))
            assert pointer, read(error)
            return pointer

        session = open_session()

        def request(operation, **args):
            return read(lib.rolithax_session_call(session, operation.encode(), encoded(args)))

        def call(operation, **args):
            reply = request(operation, **args)
            assert reply["ok"], reply
            return reply["data"]

        try:
            assert call("status")["version"] == "fixture"
            assert call("instances")[0]["name"] == "测试服"
            created = call("createInstance", name="Paper", core="paper-1.21.4.jar", minM=512, maxM=2048,
                           coreUrl="https://example.com/paper.jar", coreSha256="a" * 64)
            assert created == "7"
            call("creationStart", serverId=created)
            for _ in range(100):
                progress = call("creationPoll")
                if "progress" in progress:
                    break
                time.sleep(0.1)
            assert progress.get("serverId") == created and progress.get("progress") == 100, progress
            call("creationStop")
            # Resource center v2 bridge: validation and resolver target guards need no network.
            empty = call("resourceSearchPage", type="mod", providerId="all", offsets={})
            assert empty == {"projects": [], "nextOffsets": {}, "unavailable": []}, empty
            assert not request("resourceSearchPage", type="plugin", providerId="all", offsets={"modrinth": -1})["ok"]
            bad_type = request("resourceSearch", query="", type="bogus", gameVersion="1.21.1", loader="paper", providerId="all")
            assert not bad_type["ok"] and "不支持的资源类型" in bad_type["error"], bad_type
            bad_source = request("resourceSearch", query="", type="mod", gameVersion="1.21.1", loader="fabric", providerId="bogus")
            assert not bad_source["ok"] and "不支持的资源来源" in bad_source["error"], bad_source
            bad_detail = request("resourceDetail", projectId="fixture-project", providerId="bogus", type="mod")
            assert not bad_detail["ok"] and "不支持的资源来源" in bad_detail["error"], bad_detail
            cart_item = dict(projectId="fixture-project", providerId="modrinth", type="plugin",
                             title="Fixture Plugin", summary="", author="", slug="fixture-plugin",
                             iconUrl="", serverCompatible=True)
            blocked = call("resourceResolve", gameVersion="", loader="", items=[cart_item])
            assert blocked["blocked"] is True and blocked["entries"] == [], blocked
            assert any(issue["severity"] == "BLOCKING" and "Minecraft 版本" in issue["message"]
                       and issue["projectIds"] == ["fixture-project"] for issue in blocked["issues"]), blocked
            blocked_loader = call("resourceResolve", gameVersion="1.21.1", loader="",
                                  items=[dict(cart_item, type="mod")])
            assert blocked_loader["blocked"] is True and blocked_loader["entries"] == [], blocked_loader
            assert any(issue["severity"] == "BLOCKING" and "加载器" in issue["message"]
                       for issue in blocked_loader["issues"]), blocked_loader
            bad_install = request("resourceInstallResolved", id=7, gameVersion="1.21.1", loader="paper", items=[])
            assert not bad_install["ok"] and "安装清单为空" in bad_install["error"], bad_install
            bad_install_type = request("resourceInstallResolved", id=7, gameVersion="1.21.1", loader="paper",
                                       items=[dict(projectId="fixture-project", versionId="v1", type="bogus", providerId="modrinth")])
            assert not bad_install_type["ok"] and "不支持的资源类型" in bad_install_type["error"], bad_install_type
            installed = call("resourceInstallResolved", id=7, gameVersion="1.21.1", loader="neoforge", items=[
                dict(projectId="238222", versionId="9882346", type="mod", providerId="curseforge"),
                dict(projectId="1689768", versionId="9882347", type="mod", providerId="curseforge"),
            ])
            assert installed["id"] == "fixture-install" and installed["status"] == "queued", installed
            assert RESOURCE_INSTALL.wait(5), "resource install request did not reach the fixture daemon"
            install_body = RESOURCE_INSTALL_BODY
            assert install_body["instanceId"] == 7 and install_body["gameVersion"] == "1.21.1" and install_body["loader"] == "neoforge", install_body
            assert install_body["items"] == [
                dict(projectId="238222", versionId="9882346", type="mod", provider="curseforge"),
                dict(projectId="1689768", versionId="9882347", type="mod", provider="curseforge"),
            ], install_body
            task = call("resourceTask", taskId="fixture-install")
            assert task["status"] == "running" and task["progress"] == 40 and task["installedFiles"] == ["mods/fixture.jar"], task
            call("resourceCancel", taskId="fixture-install")
            assert RESOURCE_CANCEL.wait(5), "resource cancel request did not reach the fixture daemon"
            call("action", id=7, action="stop")
            assert ACTION.is_set()
            with tempfile.TemporaryDirectory() as directory:
                destination = Path(directory) / "服务器.properties"
                destination.write_bytes(b"previous")
                call("downloadFile", id=7, path="服务器.properties", localPath=str(destination))
                assert destination.read_bytes() == FILE
                assert list(Path(directory).iterdir()) == [destination]
            epoch = call("consoleStart", id=7)["streamEpoch"]
            console = dict(id=7, streamEpoch=epoch)
            for _ in range(100):
                snapshot = call("consolePoll", **console, afterSequence=0, afterPanelRevision=-1)
                if snapshot["connected"] and snapshot["lines"]:
                    break
                time.sleep(0.1)
            assert snapshot["lines"] == [dict(sequence=1, line=LOG)], snapshot
            assert snapshot["eulaRequired"] is True, snapshot
            panel = snapshot["panel"]
            assert panel["pluginId"] == "rolithax.paper"
            unchanged = call("consolePoll", **console, afterSequence=1, afterPanelRevision=panel["revision"])
            assert not unchanged["lines"] and "panel" not in unchanged
            call("consoleSend", **console, command="say 测试")
            assert RAW_COMMAND.wait(5), "raw command did not reach the selected instance"
            action = dict(**console, packageRevision=panel.get("packageRevision", 0), actionId="refresh-players")
            command = call("consolePanelPrepareAction", **action)
            assert command == "list"
            mismatch = request("consolePanelAction", **action, confirmedCommand="stop")
            assert not mismatch["ok"] and not COMMAND.is_set(), mismatch
            call("consolePanelAction", **action, confirmedCommand=command)
            assert COMMAND.wait(5), "command did not reach the selected instance"
            for _ in range(100):
                update = call("consolePoll", **console, afterSequence=1, afterPanelRevision=panel["revision"])
                if update.get("panel"):
                    break
                time.sleep(0.1)
            assert update["lines"] == [dict(sequence=2, line=PAPER_LOG)], update
            assert update["panel"]["revision"] > panel["revision"], update
            assert "Steve" in json.dumps(update["panel"]["values"]), update
            source = dict(
                manifest='{"id":"fixture.paper","version":"1.0.0","sdkVersion":1,"server":"paper"}',
                ui='<panel title="测试"><button id="query" label="查询" action="query"/></panel>',
                rules='commands:\n  query:\n    text: "list"\n',
            )
            assert call("consolePanelInspect", source=source) == {"query": "list"}
            imported = call("consolePanelImport", **console, source=source, allowedCommands=[])
            assert imported["pluginId"] == "fixture.paper"
            assert not request("consolePanelPrepareAction", **console, packageRevision=imported["packageRevision"], actionId="query")["ok"]
            granted = call("consolePanelImport", **console, source=source, allowedCommands=["query"])
            assert call("consolePanelPrepareAction", **console, packageRevision=granted["packageRevision"], actionId="query") == "list"
            assert not request("consolePanelPrepareAction", **console, packageRevision=imported["packageRevision"], actionId="query")["ok"]
            assert not request("consolePanelImport", **console, source=dict(source, ui="<!DOCTYPE panel>"), allowedCommands=[])["ok"]
            unchanged = call("consolePoll", **console, afterSequence=2, afterPanelRevision=granted["revision"])
            assert "panel" not in unchanged
            capabilities = call("schemaCapabilities")
            assert capabilities["protocolVersion"] == 1 and capabilities["hostPlatform"] == "macos"
            assert call("schemaLayout", id=7)["pluginDirectories"] == ["plugins"]
            assert call("schemaPreflight", id=7, kind="mcdrPlugin", target="probe")["version"] == "1.2.3"
            preflight_target = dict(id=7, kind="mod", target="test_mod")
            unknown = call("schemaPreflight", **preflight_target)
            assert unknown["status"] == "unknown"
            assert call("schemaPreflight", **preflight_target, commandProbeId=unknown["commandProbe"]["id"]) == dict(
                status="found", version="4.5.6", source="hostCommand")
            assert call("schemaTasks", id=7)[0]["title"] == "测试任务"
            source_v3 = dict(
                manifest=json.dumps(dict(
                    id="fixture.actions", name="测试任务", version="1.0.0", sdkVersion=3, server="paper", engine="lua",
                    description="C ABI fixture", authors=["Fixture"], license="MIT", homepage="https://example.test", icon="icon",
                    assets=[dict(id="icon", mediaType="image/png", sha256="0" * 64, size=8, path="assets/icon.png")],
                    actions={"task": dict(kind="host-task", taskId="fixture.status")},
                )),
                ui='<panel title="任务"><text id="status" label="状态" field="state"/><button id="run" label="运行" action="task"/></panel>',
                lua='return { initial = { state = "Ready" }, on_log = function() return {} end, '
                    'on_action = function(result) return { state = result.status } end }',
            )
            panel_v3 = call("consolePanelImport", **console, source=source_v3, allowedCommands=["task"])
            task_action = dict(**console, actionId="task", packageRevision=panel_v3["packageRevision"])
            assert call("consolePanelPrepareIntent", **task_action)["taskId"] == "fixture.status"
            assert not request("schemaRunTask", **task_action, taskId="missing")["ok"] and not TASK.is_set()
            stale_task = dict(task_action, packageRevision=granted["packageRevision"])
            assert not request("schemaRunTask", **stale_task, taskId="fixture.status")["ok"] and not TASK.is_set()
            task = call("schemaRunTask", **task_action, taskId="fixture.status")
            assert TASK.is_set() and task["output"] == "测试成功"
            result = call("consolePanelResult", **console, packageRevision=panel_v3["packageRevision"],
                          eventType="action", result=dict(status=task["status"]))
            assert result["values"]["state"] == "completed"
            restored = call("consolePanelRestore", **console)
            assert restored["pluginId"] == "rolithax.paper" and restored["revision"] > granted["revision"]
            assert "Steve" in json.dumps(restored["values"])
            for _ in range(3):
                yaml_panel = call("consolePanelImport", **console, source=source, allowedCommands=["query"])
                query = dict(**console, packageRevision=yaml_panel["packageRevision"], actionId="query")
                assert call("consolePanelPrepareAction", **query) == "list"
                lua_panel = call("consolePanelImport", **console, source=source_v3, allowedCommands=[])
                assert not request("consolePanelPrepareAction", **query)["ok"]
                denied_task = dict(**console, packageRevision=lua_panel["packageRevision"], actionId="task")
                assert call("consolePanelPrepareIntent", **denied_task) is None
                assert not request("schemaRunTask", **denied_task, taskId="fixture.status")["ok"]
                previous = restored["packageRevision"]
                restored = call("consolePanelRestore", **console)
                assert previous < yaml_panel["packageRevision"] < lua_panel["packageRevision"] < restored["packageRevision"]
                assert restored["pluginId"] == "rolithax.paper" and "Steve" in json.dumps(restored["values"])
            call("consoleStop")
            assert not request("consolePanelPrepareAction", **action)["ok"]
            redirected = open_session("/redirect")
            try:
                reply = read(lib.rolithax_session_call(redirected, b"status", b"{}"))
                assert not reply["ok"] and not REDIRECTED.is_set(), reply
            finally:
                lib.rolithax_session_close(redirected)
            denied = open_session(api_key="wrong-fixture-key")
            try:
                started = read(lib.rolithax_session_call(denied, b"consoleStart", b'{"id":7}'))
                assert started["ok"], started
                for _ in range(50):
                    rejected = read(lib.rolithax_session_call(denied, b"consolePoll", b"{}"))
                    assert rejected["ok"], rejected
                    if rejected["data"].get("error"):
                        break
                    time.sleep(0.1)
                assert not rejected["data"]["connected"] and "API Key" in rejected["data"]["error"], rejected
            finally:
                lib.rolithax_session_close(denied)
        finally:
            lib.rolithax_session_close(session)
        panel = lib.rolithax_session_open(encoded(dict(baseUrl=address, apiKey=KEY, allowHttp=True, kind="mcsl")), ctypes.byref(error))
        assert panel, read(error)
        session = panel
        try:
            assert call("status")["clientName"] == "MCSL Future"
            remote = call("instances")[0]
            assert remote["providerId"] == "fixture" and remote["status"] == 2
            assert "restart" not in remote["powers"]
            call("action", id=remote["id"], action="stop")
            console = dict(id=remote["id"], streamEpoch=call("consoleStart", id=remote["id"])["streamEpoch"])
            for _ in range(50):
                logs = call("consolePoll", **console, afterSequence=0)
                if logs["lines"]:
                    break
                time.sleep(0.1)
            assert logs["connected"] and logs["lines"][0]["line"] == "MCSL 测试日志", logs
            call("consoleSend", **console, command="say 测试")
            assert MCSL_COMMAND.wait(5)
        finally:
            lib.rolithax_session_close(panel)
            server.shutdown()
    print("Windows C ABI smoke passed (UTF-8, download, SignalR, Schema 1/3, host tasks, resource center v2 bridge, MCSL Future, redirect rejection)")


if __name__ == "__main__":
    verify(sys.argv[1])
