import { execFile } from "node:child_process";
import { openAsBlob } from "node:fs";
import { stat } from "node:fs/promises";
import { basename, extname } from "node:path";
import { promisify } from "node:util";

type Args = Record<string, unknown>;
type AdbRunner = (args: string[], signal: AbortSignal) => Promise<string | void>;
const run = promisify(execFile);
const debugPackage = "io.legado.app.debug";
const tokenHelp = "For release io.readr.app, set READR_TOKEN manually from ReadR → 我的 → 其他设置 → 对外 Agent / MCP 控制接口. " +
  "READR_ADB_AUTO=1 or READR_ADB_SERIAL enables port forwarding. Automatic token lookup via run-as is Debug-only (" + debugPackage + ").";

async function runAdb(args: string[], signal: AbortSignal): Promise<string> {
  const { stdout } = await run("adb", args, { signal, windowsHide: true, encoding: "utf8" });
  return stdout;
}

function parsePrefToken(xml: string): string {
  const match = xml.match(/<string\s+name="agentApiToken">([^<]+)<\/string>/);
  return match?.[1]?.trim() ?? "";
}

function refused(error: unknown): boolean {
  if (!(error instanceof Error)) return false;
  return ("code" in error && error.code === "ECONNREFUSED") ||
    (error instanceof AggregateError && error.errors.some(refused)) || refused(error.cause);
}

export class ReadrClient {
  private readonly base: URL;
  private readonly staticToken: boolean;
  private token: string;
  private readonly timeout: number;
  private readonly adbPrefix?: string[];
  private readonly adbArgs?: string[];
  private readonly adbRemotePort?: string;
  private forwardedPort?: string;
  private forwardPromise?: Promise<string>;
  private readonly packageName: string;

  constructor(env: NodeJS.ProcessEnv = process.env, private readonly adb: AdbRunner = runAdb) {
    const address = env.READR_URL?.trim() || "http://127.0.0.1:1122";
    if (!URL.canParse(address)) throw new Error("Invalid READR_URL; use http://host:port");
    this.base = new URL(address);
    const { protocol, hostname, port, username, password, search, hash, pathname } = this.base;
    if (!["http:", "https:"].includes(protocol) || username || password || search || hash || pathname !== "/") {
      throw new Error("READR_URL must be an HTTP(S) origin, e.g. http://127.0.0.1:1122");
    }
    this.token = env.READR_TOKEN?.trim() ?? "";
    this.staticToken = Boolean(this.token);
    this.packageName = env.READR_PACKAGE?.trim() || debugPackage;
    this.timeout = Number(env.READR_TIMEOUT_MS || 30_000);
    if (!Number.isInteger(this.timeout) || this.timeout < 1 || this.timeout > 2_147_483_647) {
      throw new Error("READR_TIMEOUT_MS must be a positive integer up to 2147483647");
    }

    const serial = env.READR_ADB_SERIAL?.trim();
    if ((serial || env.READR_ADB_AUTO === "1") && ["127.0.0.1", "localhost"].includes(hostname)) {
      this.adbPrefix = serial ? ["-s", serial] : [];
      const remote = env.READR_ADB_REMOTE_PORT?.trim() || port || (protocol === "https:" ? "443" : "80");
      this.adbRemotePort = remote;
      const local = port || remote;
      this.adbArgs = [...this.adbPrefix, "forward", "tcp:" + local, "tcp:" + remote];
    }
  }

  redact(text: string) {
    return this.token ? text.replaceAll(this.token, "[redacted]") : text;
  }

  private async resolveToken(signal: AbortSignal, forceRefresh = false): Promise<string> {
    if (this.token && !forceRefresh) return this.token;
    if (!this.adbPrefix || this.packageName === "io.readr.app") {
      throw new Error("Missing READR_TOKEN. " + tokenHelp);
    }
    const xml = await this.adb(
      [...this.adbPrefix, "shell", "run-as", this.packageName, "cat", `shared_prefs/${this.packageName}_preferences.xml`],
      signal
    ).catch(() => {
      throw new Error("ADB token lookup failed. Check USB authorization and READR_ADB_SERIAL (adb devices). " + tokenHelp);
    });
    const found = typeof xml === "string" ? parsePrefToken(xml) : "";
    if (!found) {
      throw new Error("Agent API Token not found via ADB. Enable the Agent / MCP API in ReadR. " + tokenHelp);
    }
    this.token = found;
    return found;
  }

  get(path: string, query: Args = {}) {
    const url = new URL("/api/agent/" + path, this.base);
    for (const [key, value] of Object.entries(query)) {
      if (value !== undefined) url.searchParams.set(key, String(value));
    }
    return this.request(url, { method: "GET" });
  }

  post(path: string, data: Args | FormData, timeoutMs?: number) {
    const url = new URL("/api/agent/" + path, this.base);
    if (path === "translate/chapter" && !(data instanceof FormData) &&
      (data.action === "export" || data.action === "importArchive")) {
      timeoutMs ??= Math.max(this.timeout, 300_000);
    }
    return this.request(url, {
      method: "POST",
      ...(data instanceof FormData ? { body: data } : {
        headers: { "Content-Type": "application/json; charset=utf-8" },
        body: JSON.stringify(data),
      }),
    }, timeoutMs);
  }

  async uploadBook(filePath: string) {
    const name = basename(filePath);
    if (!/^\.(txt|epub|umd|mobi|azw3?|cbz|zip|rar|7z|pdf)$/i.test(extname(name))) {
      throw new Error("Unsupported ReadR book file extension");
    }
    if (!(await stat(filePath)).isFile()) throw new Error("Expected a regular book file");
    const book = await openAsBlob(filePath, { type: "application/octet-stream" });
    const form = new FormData();
    form.set("fileName", name);
    form.set("file", book, name);
    return this.post("book/upload", form);
  }

  async close() {
    const port = this.forwardedPort;
    this.forwardedPort = undefined;
    if (!port || !this.adbPrefix) return;
    await this.adb([...this.adbPrefix, "forward", "--remove", "tcp:" + port], AbortSignal.timeout(3_000))
      .catch(() => {});
  }

  private async ensureForward(url: URL, signal: AbortSignal): Promise<URL> {
    if (!this.adbArgs || !this.adbPrefix || !this.adbRemotePort) return url;
    if (this.forwardedPort) {
      const target = new URL(url);
      target.port = this.forwardedPort;
      return target;
    }
    if (this.forwardPromise) {
      const port = await this.forwardPromise;
      const target = new URL(url);
      target.port = port;
      return target;
    }
    try {
      await this.adb(this.adbArgs, signal);
      return url;
    } catch {
      const alloc = this.forwardPromise ?? (this.forwardPromise = (async () => {
        try {
          const allocated = await this.adb(
            [...this.adbPrefix!, "forward", "tcp:0", "tcp:" + this.adbRemotePort!],
            signal
          );
          const port = typeof allocated === "string" ? allocated.trim() : "";
          if (!/^\d+$/.test(port)) throw new Error("invalid port");
          this.forwardedPort = port;
          return port;
        } finally {
          this.forwardPromise = undefined;
        }
      })());
      const port = await alloc.catch(() => {
        throw new Error("adb forward failed: check adb on PATH, USB authorization and READR_ADB_SERIAL (adb devices).");
      });
      const target = new URL(url);
      target.port = port;
      return target;
    }
  }

  private async request(url: URL, options: RequestInit, timeoutMs = this.timeout): Promise<unknown> {
    const signal = AbortSignal.timeout(timeoutMs);
    let tokenRefreshed = false;
    let refusedRetried = false;
    let activeToken = await this.resolveToken(signal);

    for (;;) {
      const headers = new Headers(options.headers);
      headers.set("Authorization", "Bearer " + activeToken);
      headers.set("X-ReadR-Token", activeToken);
      try {
        const targetUrl = await this.ensureForward(url, signal);
        const response = await fetch(targetUrl, { ...options, headers, signal, redirect: "error" });
        const { status } = response;
        if (status === 401 && !this.staticToken && this.adbPrefix && !tokenRefreshed) {
          await response.body?.cancel();
          tokenRefreshed = true;
          activeToken = await this.resolveToken(signal, true);
          continue;
        }
        if (status === 401 || status === 403) {
          await response.body?.cancel();
          throw new Error(status === 401
            ? "ReadR 401: check READR_TOKEN against the Agent API Token."
            : "ReadR 403: enable Agent API in ReadR → 我的 → 其他设置 → 对外 Agent / MCP 控制接口. For Wi-Fi, disable 仅限本机 USB / ADB 访问.");
        }
        const result = await response.json().catch(() => null);
        if (!response.ok || result?.isSuccess !== true) {
          const message = typeof result?.errorMsg === "string" && result.errorMsg.trim();
          const detail = message || "Invalid ReadR response; check READR_URL and Agent API version.";
          throw new Error((response.ok ? "" : "ReadR HTTP " + status + ": ") + this.redact(detail));
        }
        return result.data ?? null;
      } catch (error) {
        if (signal.aborted) throw new Error("ReadR timed out after " + timeoutMs + " ms.");
        if (refused(error)) {
          await this.close();
          if (!refusedRetried && this.adbArgs) {
            refusedRetried = true;
            continue;
          }
          throw new Error("ECONNREFUSED: start Web Service in ReadR or check USB/Wi-Fi and READR_URL.");
        }
        if (error instanceof TypeError) throw new Error("ReadR connection failed; check READR_URL and USB/Wi-Fi.");
        throw error;
      }
    }
  }
}
