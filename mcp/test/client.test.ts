import assert from "node:assert/strict";
import { writeFile, unlink } from "node:fs/promises";
import { createServer, type RequestListener } from "node:http";
import { once } from "node:events";
import { test, type TestContext } from "node:test";
import { fileURLToPath } from "node:url";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { ReadrClient } from "../src/client.js";
import { registerTools } from "../src/tools.js";

const token = "test-secret-not-for-output";

async function mockReadr(t: TestContext, handler: RequestListener) {
  const server = createServer(handler);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => {
    server.close();
    server.closeAllConnections();
  });
  const address = server.address();
  assert(address && typeof address === "object");
  return { READR_URL: "http://127.0.0.1:" + address.port, READR_TOKEN: token };
}

test("sends both auth headers, encodes query strings and unwraps falsy data", async t => {
  const requests: Array<{ path?: string; auth?: string; token?: string | string[] }> = [];
  const env = await mockReadr(t, (req, res) => {
    requests.push({ path: req.url, auth: req.headers.authorization, token: req.headers["x-readr-token"] });
    res.end(JSON.stringify({ isSuccess: true, errorMsg: "", data: false }));
  });
  const client = new ReadrClient(env);
  assert.equal(await client.get("books", { query: "A&B 书", limit: 2 }), false);
  await assert.rejects(new ReadrClient({ ...env, READR_TOKEN: "" }).get("status"), /READR_TOKEN/);
  assert.deepEqual(requests, [{
    path: "/api/agent/books?query=A%26B+%E4%B9%A6&limit=2", auth: "Bearer " + token, token,
  }]);
});

test("explains auth, API and HTTP errors, redacts secrets and refuses redirects", async t => {
  const env = await mockReadr(t, (req, res) => {
    const status = Number(req.url?.split("/").pop());
    if (status === 302) res.setHeader("location", "/api/agent/401");
    res.writeHead(status);
    res.end(status === 502 ? "Bad gateway" :
      JSON.stringify({ isSuccess: false, errorMsg: "Invalid rule: " + token }));
  });
  const client = new ReadrClient(env);
  await assert.rejects(client.get("401"), /401.*READR_TOKEN/);
  await assert.rejects(client.get("403"), /403.*我的.*其他设置/);
  await assert.rejects(client.get("200"), { message: "Invalid rule: [redacted]" });
  await assert.rejects(client.get("502"), /HTTP 502/);
  await assert.rejects(client.get("302"), /connection failed/);
});

test("enforces default and per-request timeouts even when the body stalls", async t => {
  const env = await mockReadr(t, (_req, res) => { res.write("{"); });
  const client = new ReadrClient({ ...env, READR_TIMEOUT_MS: "75" });
  await assert.rejects(client.get("status"), /timed out after 75 ms/);
  await assert.rejects(client.post("source/debug", {}, 100), /timed out after 100 ms/);
});

test("ADB forwards only loopback and retries exactly once on connection refusal", async t => {
  const forwards: string[][] = [];
  const adb = async (args: string[]) => { forwards.push(args); };
  const refusal = new TypeError("fetch failed", {
    cause: Object.assign(new Error(), { code: "ECONNREFUSED" }),
  });
  const fetchMock = t.mock.method(globalThis, "fetch", async () => { throw refusal; });
  const serial = { READR_TOKEN: token, READR_ADB_SERIAL: "device-1" };
  await assert.rejects(new ReadrClient(serial, adb).get("status"), /ECONNREFUSED.*Web Service.*USB\/Wi-Fi/);
  const expected = ["-s", "device-1", "forward", "tcp:1122", "tcp:1122"];
  assert.deepEqual(forwards, [expected, expected]);
  assert.equal(fetchMock.mock.callCount(), 2);
  fetchMock.mock.mockImplementation(async () => Response.json({ isSuccess: true, data: 42 }));
  const auto = { READR_TOKEN: token, READR_ADB_AUTO: "1", READR_URL: "http://localhost:2222" };
  assert.equal(await new ReadrClient(auto, adb).get("status"), 42);
  assert.deepEqual(forwards[2], ["forward", "tcp:2222", "tcp:2222"]);
  await new ReadrClient({ ...serial, READR_URL: "http://192.168.1.2:1122" }, adb).get("status");
  await new ReadrClient({ READR_TOKEN: token }, adb).get("status");
  assert.equal(forwards.length, 3);
});

test("release uses a manual token with automatic forwarding and explains Debug-only discovery", async t => {
  const env = await mockReadr(t, (_req, res) => res.end(JSON.stringify({ isSuccess: true, data: true })));
  const release = { ...env, READR_PACKAGE: "io.readr.app", READR_ADB_AUTO: "1" };
  const calls: string[][] = [];
  const adb = async (args: string[]) => { calls.push(args); };
  assert.equal(await new ReadrClient(release, adb).get("status"), true);
  await assert.rejects(new ReadrClient({ ...release, READR_TOKEN: "" }, adb).get("status"),
    /io\.readr\.app.*READR_TOKEN.*run-as.*io\.legado\.app\.debug/);
  assert.deepEqual(calls.map(args => args[0]), ["forward"]);
});

test("auto-reads the Debug token over ADB when READR_TOKEN is omitted and refreshes on 401", async t => {
  let active = "adb-token-v1";
  const adbCalls: string[][] = [];
  const adb = async (args: string[]) => {
    adbCalls.push(args);
    if (args.includes("cat")) {
      return `<map><string name="agentApiToken">${active}</string></map>`;
    }
    return "";
  };
  const env = await mockReadr(t, (req, res) => {
    if (req.headers["x-readr-token"] !== active) {
      res.writeHead(401);
      res.end(JSON.stringify({ isSuccess: false, errorMsg: "bad token" }));
      return;
    }
    res.end(JSON.stringify({ isSuccess: true, data: { ok: true } }));
  });
  const client = new ReadrClient({ READR_URL: env.READR_URL, READR_ADB_SERIAL: "dev-1" }, adb);
  assert.deepEqual(await client.get("status"), { ok: true });
  active = "adb-token-v2";
  assert.deepEqual(await client.get("status"), { ok: true });
  assert.equal(adbCalls.filter(c => c.includes("cat")).length, 2);
  assert.deepEqual(adbCalls[0].slice(2, 5), ["shell", "run-as", "io.legado.app.debug"]);
});

test("falls back to dynamic tcp:0 adb forward when fixed local port is reserved", async t => {
  const env = await mockReadr(t, (_req, res) => {
    res.end(JSON.stringify({ isSuccess: true, data: { dynamic: true } }));
  });
  const dynamicPort = new URL(env.READR_URL).port;
  const calls: string[][] = [];
  const adb = async (args: string[]) => {
    calls.push(args);
    if (args.includes("tcp:1122") && !args.includes("tcp:0")) throw new Error("WSAEACCES 10013");
    if (args.includes("tcp:0")) return dynamicPort + "\n";
    return "";
  };
  const client = new ReadrClient({ READR_TOKEN: token, READR_ADB_SERIAL: "dev-win" }, adb);
  const [a, b] = await Promise.all([client.get("status"), client.get("status")]);
  assert.deepEqual(a, { dynamic: true });
  assert.deepEqual(b, { dynamic: true });
  assert.equal(calls.filter(c => c.includes("tcp:0")).length, 1);
  await client.close();
  assert.equal(calls.filter(c => c.includes("--remove")).length, 1);
  await assert.rejects(
    new ReadrClient({ READR_URL: "http://192.168.1.9:1122", READR_ADB_SERIAL: "dev-win" }, adb).get("status"),
    /READR_TOKEN/
  );
});

test("uploads a local file as multipart with its original basename and bytes", async t => {
  const filename = "测试-" + process.pid + ".epub";
  const filePath = fileURLToPath(new URL(filename, import.meta.url));
  const bytes = Buffer.from([0, 127, 128, 255, 10, 13]);
  await writeFile(filePath, bytes, { flag: "wx" });
  t.after(() => unlink(filePath));
  const forms: FormData[] = [];
  const env = await mockReadr(t, async (req, res) => {
    const chunks: Buffer[] = [];
    for await (const part of req) chunks.push(part);
    forms.push(await new Response(Buffer.concat(chunks), {
      headers: { "Content-Type": req.headers["content-type"]! },
    }).formData());
    res.end(JSON.stringify({ isSuccess: true, data: req.method + " " + req.url }));
  });
  assert.equal(await new ReadrClient(env).uploadBook(filePath), "POST /api/agent/book/upload");
  assert.equal(forms.length, 1);
  assert.equal(forms[0].get("fileName"), filename);
  const file = forms[0].get("file");
  assert(file instanceof File);
  assert.equal(file.name, filename);
  assert.deepEqual(Buffer.from(await file.arrayBuffer()), bytes);
});

test("MCP lists 34 annotated tools and routes validated calls to ReadR", async t => {
  const requests: Array<{ path?: string; method?: string; data?: unknown }> = [];
  const env = await mockReadr(t, async (req, res) => {
    let body = "";
    req.setEncoding("utf8");
    for await (const chunk of req) body += chunk;
    requests.push({ method: req.method, path: req.url, data: body ? JSON.parse(body) : undefined });
    if (req.url === "/api/agent/book/delete") res.writeHead(403);
    res.end(JSON.stringify({ isSuccess: true, data: { result: "ok", echo: token } }));
  });
  const client = new Client({ name: "readr-test", version: "1" });
  const server = new McpServer({ name: "readr", version: "1" });
  const readr = new ReadrClient(env);
  const post = t.mock.method(readr, "post");
  registerTools(server, readr);
  const [transport, serverTransport] = InMemoryTransport.createLinkedPair();
  t.after(() => server.close());
  t.after(() => client.close());
  await server.connect(serverTransport);
  await client.connect(transport);
  const { tools } = await client.listTools();
  assert.equal(tools.length, 34);
  const readOnly = new Set([
    "status", "find", "list_books", "get_toc", "read_chapters", "list_bookmarks",
    "list_settings", "get_reader_style", "list_sources", "get_source", "list_replace_rules",
    "test_replace_rule", "list_txt_toc_rules", "preview_txt_toc_rule", "list_tts_engines", "diagnostics",
  ]);
  const writes = new Set([
    "update_settings", "update_reader_style", "manage_book", "upload_book", "save_bookmark",
    "save_source", "debug_source", "save_replace_rule", "save_txt_toc_rule", "save_tts_engine", "test_tts_engine", "test_tts_emotion",
  ]);
  const deletes = new Set(["delete_book", "delete_bookmark", "delete_sources", "delete_replace_rule",
    "delete_txt_toc_rule", "delete_tts_engine"]);
  for (const { name, annotations } of tools) {
    assert.match(name, /^readr_/);
    const key = name.slice(6);
    assert(annotations);
    assert.equal(annotations.readOnlyHint, readOnly.has(key), name);
    assert.equal(annotations.destructiveHint, deletes.has(key), name);
    assert.equal(typeof annotations.idempotentHint, "boolean", name);
    assert.equal(typeof annotations.openWorldHint, "boolean", name);
    if (["debug_source", "test_tts_engine", "test_tts_emotion"].includes(key)) assert.equal(annotations.openWorldHint, true);
    assert(readOnly.delete(key) || writes.delete(key) || deletes.delete(key), name);
  }
  const bookUrl = "file:///示例 & 1.txt";
  const call = (name: string, args: object) => client.callTool({ name, arguments: { ...args } });
  const result = await call("readr_read_chapters", { bookUrl });
  assert.deepEqual(result.content, [{ type: "text", text: '{"result":"ok","echo":"[redacted]"}' }]);
  assert.deepEqual(requests[0], { method: "POST", path: "/api/agent/chapters",
    data: { bookUrl, upToCurrentProgress: true, cachedOnly: true, cleanText: true } });
  await call("readr_get_toc", { bookUrl, upToCurrentProgress: false });
  assert.equal(requests[1].method, "GET");
  const toc = new URL(requests[1].path!, env.READR_URL);
  assert.equal(toc.pathname, "/api/agent/toc");
  assert.equal(toc.searchParams.get("bookUrl"), bookUrl);
  assert.equal(toc.searchParams.get("upToCurrentProgress"), "false");
  assert.equal((await call("readr_manage_book", { action: "delete", bookUrl })).isError, true);
  assert.equal((await call("readr_manage_book", { action: "set_group", bookUrl })).isError, true);
  assert.equal((await call("readr_test_replace_rule", {
    text: "abc", rule: { pattern: "abc", replacement: "@js:1" },
  })).isError, true);
  assert.equal((await call("readr_delete_book", {})).isError, true);
  assert.equal(requests.length, 2);
  const denied = await call("readr_delete_book", { bookUrl });
  assert.equal(denied.isError, true);
  assert.match(JSON.stringify(denied.content), /403/);
  assert.deepEqual(requests[2], { method: "POST", path: "/api/agent/book/delete", data: { bookUrl } });
  const updates = { textSize: 22, letterSpacing: 0.1 };
  await call("readr_update_reader_style", { updates });
  assert.deepEqual(requests[3], {
    method: "POST", path: "/api/agent/readerStyle/update", data: { updates },
  });
  await call("readr_save_tts_engine", {
    engine: { name: "emotion", url: "https://tts.test", emotionTagMode: "style_var", emotionStyleOptions: "温柔,冷淡" },
  });
  assert.deepEqual(requests[4], {
    method: "POST", path: "/api/agent/ttsEngine/save",
    data: { engine: { name: "emotion", url: "https://tts.test", emotionTagMode: "style_var", emotionStyleOptions: "温柔,冷淡" } },
  });
  await call("readr_test_tts_emotion", { mode: "mimo", paragraphs: ["你好。"] });
  assert.deepEqual(requests[5], {
    method: "POST", path: "/api/agent/ttsEmotion/test", data: { mode: "mimo", paragraphs: ["你好。"] },
  });
  assert.equal(post.mock.calls.at(-1)?.arguments[2], 125_000);
  await call("readr_test_tts_emotion", {});
  assert.deepEqual(requests[6], { method: "POST", path: "/api/agent/ttsEmotion/test", data: {} });
  const sample = { mode: "style_var", styleOptions: "平静,轻声", paragraphs: Array(15).fill("你好") };
  await call("readr_test_tts_emotion", sample);
  assert.deepEqual(requests[7].data, sample);
  for (const bad of [{ paragraphs: [] }, { paragraphs: [" "] }, { paragraphs: Array(16).fill("x") },
    { mode: "off" }, { styleOptions: 1 }]) {
    assert.equal((await call("readr_test_tts_emotion", bad)).isError, true);
  }
  const invalid = { engine: { id: "1", emotionTagMode: "bogus" } };
  assert.equal((await call("readr_save_tts_engine", invalid)).isError, true);
  assert.equal(requests.length, 8);
  await call("readr_test_tts_engine", { id: "1" });
  assert.equal(requests[8].path, "/api/agent/ttsEngine/test");
  assert.equal(post.mock.calls.at(-1)?.arguments[2], 100_000);
  for (const temperature of [0.3, "0.3"]) {
    const data = { updates: { ttsEmotionLlmTemperature: temperature } };
    await call("readr_update_settings", data);
    assert.deepEqual(requests.at(-1), { method: "POST", path: "/api/agent/settings/update", data });
  }
});
