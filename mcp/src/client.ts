import { execFile } from "node:child_process";
import { openAsBlob } from "node:fs";
import { stat } from "node:fs/promises";
import { basename, extname } from "node:path";
import { promisify } from "node:util";

type Args = Record<string, unknown>;
const run = promisify(execFile);

async function forward(args: string[], signal: AbortSignal) {
  await run("adb", args, { signal, windowsHide: true });
}

function refused(error: unknown): boolean {
  if (!(error instanceof Error)) return false;
  return ("code" in error && error.code === "ECONNREFUSED") ||
    (error instanceof AggregateError && error.errors.some(refused)) || refused(error.cause);
}

export class ReadrClient {
  private readonly base: URL;
  private readonly token: string;
  private readonly timeout: number;
  private readonly adbArgs?: string[];

  constructor(env: NodeJS.ProcessEnv = process.env, private readonly adb = forward) {
    const address = env.READR_URL?.trim() || "http://127.0.0.1:1122";
    if (!URL.canParse(address)) throw new Error("Invalid READR_URL; use http://host:port");
    this.base = new URL(address);
    const { protocol, hostname, port, username, password, search, hash, pathname } = this.base;
    if (!["http:", "https:"].includes(protocol) || username || password || search || hash || pathname !== "/") {
      throw new Error("READR_URL must be an HTTP(S) origin, e.g. http://127.0.0.1:1122");
    }
    this.token = env.READR_TOKEN?.trim() ?? "";
    this.timeout = Number(env.READR_TIMEOUT_MS || 30_000);
    if (!Number.isInteger(this.timeout) || this.timeout < 1 || this.timeout > 2_147_483_647) {
      throw new Error("READR_TIMEOUT_MS must be a positive integer up to 2147483647");
    }

    const serial = env.READR_ADB_SERIAL?.trim();
    if ((serial || env.READR_ADB_AUTO === "1") && ["127.0.0.1", "localhost"].includes(hostname)) {
      const tcp = "tcp:" + (port || (protocol === "https:" ? "443" : "80"));
      this.adbArgs = [...(serial ? ["-s", serial] : []), "forward", tcp, tcp];
    }
  }

  redact(text: string) {
    return this.token ? text.replaceAll(this.token, "[redacted]") : text;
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

  private async request(url: URL, options: RequestInit, timeoutMs = this.timeout): Promise<unknown> {
    if (!this.token) throw new Error("Set READR_TOKEN to the Agent API Token from ReadR.");
    const headers = new Headers(options.headers);
    headers.set("Authorization", "Bearer " + this.token);
    headers.set("X-ReadR-Token", this.token);
    const signal = AbortSignal.timeout(timeoutMs);

    for (let attempt = 0; ; attempt++) {
      try {
        if (this.adbArgs) {
          await this.adb(this.adbArgs, signal).catch(() => {
            throw new Error("adb forward failed: check adb on PATH, USB authorization and READR_ADB_SERIAL (adb devices).");
          });
        }
        const response = await fetch(url, { ...options, headers, signal, redirect: "error" });
        const { status } = response;
        if (status === 401 || status === 403) {
          await response.body?.cancel();
          throw new Error(status === 401
            ? "ReadR 401: check READR_TOKEN against the Agent API Token."
            : "ReadR 403: enable Agent API in ReadR → 我的 → 其他设置 → Agent / MCP 接口. For Wi-Fi, disable 仅限本机 USB / ADB 访问.");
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
          if (attempt === 0 && this.adbArgs) continue;
          throw new Error("ECONNREFUSED: start Web Service in ReadR or check USB/Wi-Fi and READR_URL.");
        }
        if (error instanceof TypeError) throw new Error("ReadR connection failed; check READR_URL and USB/Wi-Fi.");
        throw error;
      }
    }
  }
}
