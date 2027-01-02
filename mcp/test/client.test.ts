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

test("uses at least 300s timeout for translate export and importArchive", async t => {
  const env = await mockReadr(t, (_req, res) => {
    res.end(JSON.stringify({ isSuccess: true, data: { ok: true } }));
  });
  const timeouts: number[] = [];
  const origTimeout = AbortSignal.timeout;
  t.mock.method(AbortSignal, "timeout", (ms: number) => {
    timeouts.push(ms);
    return origTimeout(ms);
  });
  const client = new ReadrClient({ ...env, READR_TIMEOUT_MS: "15000" });
  await client.post("translate/chapter", { bookUrl: "book://1", action: "export", exportDirPath: "/sdcard/Download" });
  await client.post("translate/chapter", { bookUrl: "book://1", action: "importArchive", archivePath: "/sdcard/a.readr-trans.zip" });
  assert.deepEqual(timeouts, [300_000, 300_000]);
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

test("MCP registers annotated tools and routes validated requests to ReadR", async t => {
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
  assert(tools.length > 0);
  for (const { name, annotations } of tools) {
    assert.match(name, /^readr_/);
    assert(annotations);
    assert.equal(typeof annotations.readOnlyHint, "boolean", name);
    assert.equal(typeof annotations.destructiveHint, "boolean", name);
    assert.equal(typeof annotations.idempotentHint, "boolean", name);
    assert.equal(typeof annotations.openWorldHint, "boolean", name);
    assert(!(annotations.readOnlyHint && annotations.destructiveHint), name);
  }
  const bookUrl = "file:///示例 & 1.txt";
  const call = (name: string, args: object) => client.callTool({ name, arguments: { ...args } });
  const read = await call("readr_read_chapters", { bookUrl });
  assert.deepEqual(read.content, [{ type: "text", text: '{"result":"ok","echo":"[redacted]"}' }]);
  assert.deepEqual(requests[0], {
    method: "POST", path: "/api/agent/chapters",
    data: { bookUrl, upToCurrentProgress: true, cachedOnly: true, cleanText: true },
  });
  for (const [name, args] of [
    ["readr_manage_book", { action: "delete", bookUrl }],
    ["readr_test_replace_rule", { text: "abc", rule: { pattern: "abc", replacement: "@js:1" } }],
    ["readr_translate_start", { bookUrl, startChapterIndex: 0, approxPages: 1, chapterCount: 1 }],
    ["readr_translate_start", { bookUrl, termSrc: "Alice", overwriteManual: true }],
    ["readr_translate_start", { bookUrl, termSrc: "Alice", startChapterIndex: 0 }],
    ["readr_translate_start", { bookUrl, termSrc: "Alice", forceRetranslate: true }],
    ["readr_translate_mcp_save", { server: { name: "Bad", url: "https://user:pass@mcp.example.com/mcp" } }],
    ["readr_translate_mcp_save", { server: { name: "BadUser", url: "https://token@mcp.example.com/mcp" } }],
    ["readr_translate_glossary_save", { bookUrl, sharedId: "a", importRaw: "x" }],
    ["readr_translate_chapter_edit", { bookUrl, chapterIndex: 0, action: "editParagraph" }],
  ] as const) {
    assert.equal((await call(name, args)).isError, true, name);
  }
  assert.equal(requests.length, 1);
  assert.match(JSON.stringify((await call("readr_delete_book", { bookUrl })).content), /403/);
  await call("readr_test_tts_emotion", { mode: "mimo", paragraphs: ["你好。"] });
  assert.equal(post.mock.calls.at(-1)?.arguments[2], 125_000);
  await call("readr_translate_mcp_save", { server: { name: "Exa", url: "https://mcp.exa.ai/mcp" }, verify: true });
  assert.equal(post.mock.calls.at(-1)?.arguments[2], 75_000);
  await call("readr_translate_status", { bookUrl });
  assert.equal(requests.at(-1)?.path, "/api/agent/translate/status?" + new URLSearchParams({ bookUrl }));
  await call("readr_translate_glossary", { sharedId: "shared" });
  assert.equal(requests.at(-1)?.path, "/api/agent/translate/glossary?sharedId=shared");
  const chapter = { bookUrl, chapterIndex: 0 };
  for (const [name, path, args] of [
    ["start", "start", { bookUrl, startChapterIndex: 0, approxPages: 6, charsPerPage: 420 }],
    ["cancel", "cancel", { bookUrl }],
    ["glossary_save", "glossary/save", { sharedId: "shared", entry: { src: "Moon", dst: "月" } }],
    ["glossary_delete", "glossary/save", { bookUrl, deleteSrc: "Moon" }],
    ["chapter", "chapter", { ...chapter, bilingual: true }],
    ["chapter_edit", "chapter", { ...chapter, action: "editParagraph", paragraphIndex: 0, newDst: "月" }],
    ["export", "chapter", { bookUrl, format: "epub", exportDirPath: "content://tree/books" }],
  ] as const) {
    const res = await call("readr_translate_" + name, args);
    assert(!res.isError, JSON.stringify(res.content));
    assert.deepEqual(requests.at(-1), {
      method: "POST", path: "/api/agent/translate/" + path,
      data: name === "export" ? { ...args, action: "export" } : args,
    });
  }
});
