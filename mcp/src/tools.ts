import type { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import type { ReadrClient } from "./client.js";

const read = { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false };
const readNetwork = { ...read, openWorldHint: true };
const write = { ...read, readOnlyHint: false, idempotentHint: false };
const update = { ...write, idempotentHint: true };
const execute = { ...write, openWorldHint: true };
const remove = { ...update, destructiveHint: true };

const empty = z.strictObject({});
const nonblank = z.string().regex(/\S/);
const bookUrl = nonblank.describe("Exact bookUrl from readr_list_books, including local paths.");
const query = z.string().optional();
const index = z.int().min(0).max(2_147_483_647);
const long = z.union([z.int(), z.string().regex(/^-?\d+$/)]).describe("Use decimal strings for large IDs.");
const page = { query, limit: z.int().min(1).max(200).optional() };
const upToCurrentProgress = z.boolean().default(true).describe("Exclude chapters after the current chapter.");
const cachedOnly = z.boolean().default(true).describe("False allows fetching missing text from external book sources.");

export function registerTools(server: McpServer, client: ReadrClient) {
  function tool(
    name: string, description: string, annotations: typeof read,
    inputSchema: z.ZodObject, method: "GET" | "POST", path: string, timeout?: number,
  ) {
    server.registerTool("readr_" + name, { description, annotations, inputSchema }, async (args) => {
      try {
        const data = method === "GET" ? await client.get(path, args)
          : path === "book/upload" ? await client.uploadBook(z.string().parse(args.filePath))
          : await client.post(path, args, timeout);
        const text = typeof data === "string" ? data : JSON.stringify(data);
        return { content: [{ type: "text", text: client.redact(text) }] };
      } catch (error) {
        const text = error instanceof Error ? error.message : "ReadR request failed";
        return { isError: true, content: [{ type: "text", text: client.redact(text) }] };
      }
    });
  }

  tool("status", "Check ReadR connectivity, app version, library counts and last read book.",
    read, empty, "GET", "status");
  tool("find", "Search ReadR. By default searches all scopes except toc and content unless bookUrl is supplied. Explicit toc/content scopes without bookUrl use the last read book.",
    readNetwork, z.strictObject({
      query: nonblank,
      scopes: z.array(z.enum(["books", "toc", "content", "bookmarks", "sources", "replace_rules",
        "txt_toc_rules", "tts_engines", "settings"])).min(1).optional(),
      bookUrl: bookUrl.optional(), maxPerScope: z.int().min(1).max(30).optional(),
      upToCurrentProgress, cachedOnly,
    }), "POST", "find");
  tool("list_books", "List bookshelf books by latest reading time, including bookUrl and reading progress.",
    read, z.strictObject({
      ...page, filter: z.enum(["all", "reading", "unread", "finished", "local"]).optional(),
      groupId: long.optional(),
    }), "GET", "books");
  tool("get_toc", "List zero-based chapter indexes, titles and cache status. Set upToCurrentProgress=false to include future titles.",
    read, z.strictObject({
      bookUrl, query, offset: index.optional(), limit: z.int().min(1).max(500).optional(), upToCurrentProgress,
    }), "GET", "toc");
  tool("read_chapters", "Read up to 10 chapters, starting at the current chapter by default. Anti-spoiler: upToCurrentProgress=true excludes later chapters (the entire current chapter is visible). cachedOnly=true uses local/cached text only. Disable only with permission. Explicit indices override startIndex/count.",
    readNetwork, z.strictObject({
      bookUrl, startIndex: index.optional(), count: z.int().min(1).max(10).optional(),
      indices: z.array(index).min(1).max(10).optional(), upToCurrentProgress, cachedOnly,
      cleanText: z.boolean().default(true), maxChars: z.int().min(1).max(60_000).optional(),
    }), "POST", "chapters");
  tool("list_bookmarks", "List bookmarks and their time IDs. Progress filtering applies to global and single-book queries.",
    read, z.strictObject({ ...page, bookUrl: bookUrl.optional(), upToCurrentProgress }), "GET", "bookmarks");
  tool("list_settings", "List available settings, keys, current values and allowed changes.",
    read, z.strictObject({ category: z.string().optional(), query }), "GET", "settings");
  tool("get_reader_style", "Get the current reader appearance and typography.",
    read, empty, "GET", "readerStyle");
  const enabledOnly = z.boolean().optional();
  const sourceUrl = nonblank.describe("Exact bookSourceUrl from readr_list_sources.");
  const replacement = z.strictObject({
    pattern: z.string().min(1), replacement: z.string().optional(), isRegex: z.boolean().optional(),
    timeoutMillisecond: z.int().positive().optional(),
  });
  tool("list_sources", "List book sources by name, URL, group or enabled state.",
    read, z.strictObject({ ...page, group: z.string().optional(), enabledOnly }), "GET", "sources");
  tool("get_source", "Get a saved source definition by URL, with sensitive headers masked.",
    read, z.strictObject({ url: sourceUrl }), "GET", "source");
  tool("list_replace_rules", "List text replacement rules with IDs, patterns and scope.",
    read, z.strictObject({ ...page, enabledOnly }), "GET", "replaceRules");
  tool("test_replace_rule", "Preview a literal or regex replacement on supplied text or a cached book chapter. No JavaScript or saving. Defaults to the current chapter.",
    read, z.strictObject({
      rule: replacement.extend({ replacement: z.string().regex(/^(?!@js:)/).optional() }),
      text: z.string().optional(), bookUrl: bookUrl.optional(), chapterIndex: index.optional(),
    }).refine(v => v.text !== undefined || v.bookUrl !== undefined, "Supply text or bookUrl."),
    "POST", "replaceRule/test");
  tool("list_txt_toc_rules", "List TXT chapter detection rules with IDs and expressions.",
    read, z.strictObject({ query, enabledOnly }), "GET", "txtTocRules");
  tool("preview_txt_toc_rule", "Preview chapter titles matched by a multiline regex in a local TXT book without saving.",
    read, z.strictObject({ bookUrl, rule: nonblank }), "POST", "txtTocRule/preview");
  tool("list_tts_engines", "List HTTP speech engines, default engine ID and rate with secrets masked.",
    read, empty, "GET", "ttsEngines");
  tool("diagnostics", "Inspect ReadR service state, recent redacted logs, cookie domains and backup path.",
    read, empty, "GET", "diagnostics");

  tool("update_settings", "Apply setting keys and values from readr_list_settings. Inspect both applied and errors for partial success.",
    update, z.strictObject({
      updates: z.object({
        ttsEmotionLlmTemperature: z.union([z.number().min(0).max(2), z.string()]).optional(),
      }).catchall(z.union([z.boolean(), z.int(), z.string()])),
    }), "POST", "settings/update");
  const padding = z.int().min(0).max(100).optional();
  const spacing = z.int().min(0).max(30).optional();
  const color = z.string().regex(/^#[0-9a-fA-F]{6}$/).optional();
  tool("update_reader_style", "Apply selected style fields to the current or specified preset. Colors are #RRGGBB.",
    update, z.strictObject({
      updates: z.strictObject({
        styleSelect: index.optional(), shareLayout: z.boolean().optional(), name: nonblank.max(64).optional(),
        textSize: z.int().min(10).max(50).optional(), letterSpacing: z.number().min(-0.5).max(0.5).optional(),
        lineSpacingExtra: spacing, paragraphSpacing: spacing, pageAnim: z.int().min(0).max(4).optional(),
        paddingTop: padding, paddingBottom: padding, paddingLeft: padding, paddingRight: padding,
        titleMode: z.int().min(0).max(2).optional(), titleSize: z.int().min(0).max(10).optional(),
        textColor: color, bgStr: color,
      }),
    }), "POST", "readerStyle/update");
  tool("manage_book", "Set group (groupId; 0 clears), update progress (durChapterIndex and/or durChapterPos, position defaults to 0), refresh the TOC from the source, or set per-book overrides. Cannot delete.",
    execute, z.strictObject({
      bookUrl, action: z.enum(["set_group", "update_progress", "refresh_toc", "set_overrides"]),
      groupId: long.optional(), durChapterIndex: index.optional(), durChapterPos: index.optional(),
      useReplaceRule: z.boolean().nullish(), readAloudRubyMode: z.enum(["inherit", "ruby", "original"]).optional(),
      ttsEngine: z.string().nullish(),
    }).refine(v => {
      switch (v.action) {
        case "set_group": return v.groupId !== undefined;
        case "update_progress": return v.durChapterIndex !== undefined || v.durChapterPos !== undefined;
        case "set_overrides": return v.useReplaceRule !== undefined ||
          v.readAloudRubyMode !== undefined || v.ttsEngine !== undefined;
        case "refresh_toc": return true;
      }
    }, "Supply the fields required by the selected book action."), "POST", "book/manage");
  tool("upload_book", "Read a book file from this computer and import it into ReadR on the connected device. Use only a user-approved path.",
    execute, z.strictObject({
      filePath: nonblank.describe("Absolute PC path to a TXT, EPUB, UMD, MOBI, AZW, AZW3, CBZ, ZIP, RAR, 7Z or PDF file."),
    }), "POST", "book/upload");
  tool("save_bookmark", "Create a bookmark with a note, defaulting to the current reading position.",
    write, z.strictObject({
      bookUrl, content: z.string(), chapterIndex: index.optional(), chapterPos: index.optional(),
      bookText: z.string().optional().describe("Quoted passage."),
    }), "POST", "bookmark/save");
  tool("save_source", "Insert or replace a complete ReadR source by bookSourceUrl. Preserve any existing rules you want to keep.",
    update, z.strictObject({
      source: z.looseObject({ bookSourceUrl: sourceUrl, bookSourceName: nonblank })
        .describe("Full BookSource object, including any ruleSearch, ruleBookInfo, ruleToc and ruleContent definitions."),
    }), "POST", "source/save");
  tool("debug_source", "Execute a saved source's rules and network requests with a debug key. Returns filtered logs.",
    execute, z.strictObject({
      bookSourceUrl: sourceUrl, key: nonblank.describe("Search keyword or ReadR debug key."),
      timeoutSec: z.int().min(5).max(45).optional(),
    }), "POST", "source/debug", 55_000);
  tool("save_replace_rule", "Save a replacement rule. Omit id to create, or supply the existing ID to replace.",
    write, z.strictObject({
      rule: replacement.extend({
        id: long.optional(), name: nonblank, group: z.string().nullish(), scope: z.string().nullish(),
        scopeTitle: z.boolean().optional(), scopeContent: z.boolean().optional(), excludeScope: z.string().nullish(),
        isEnabled: z.boolean().optional(), order: z.int().optional(),
      }),
    }), "POST", "replaceRule/save");
  tool("save_txt_toc_rule", "Save a TXT chapter detection regex. Omit id to create, or supply an ID to replace.",
    write, z.strictObject({
      id: long.optional(), name: nonblank, rule: nonblank, example: z.string().nullish(),
      serialNumber: z.int().optional(), enable: z.boolean().optional(),
    }), "POST", "txtTocRule/save");
  tool("save_tts_engine", "Save a ReadR HTTP speech engine. Supply name and url to create, or id to edit an existing engine.",
    write, z.strictObject({
      engine: z.looseObject({
        id: long.optional(), name: nonblank.optional(), url: nonblank.optional(),
        header: z.string().nullish(), contentType: z.string().nullish(),
        emotionTagMode: z.enum(["off", "mimo", "elevenlabs", "style_var"]).optional(),
        emotionStyleOptions: z.string().nullish(),
      }).refine(e => e.id !== undefined || (e.name && e.url), "New engines require name and url."),
    }), "POST", "ttsEngine/save");
  tool("test_tts_engine", "Send text to a configured speech engine for synthesis. Returns status, latency and audio size.",
    execute, z.strictObject({ id: long, text: z.string().optional(), rate: z.int().min(5).max(50).optional() }),
    "POST", "ttsEngine/test", 100_000);
  tool("test_tts_emotion", "Send sample paragraphs to the configured LLM to preview emotion tags.", execute, z.strictObject({
    mode: z.enum(["mimo", "elevenlabs", "style_var"]).optional(),
    styleOptions: z.string().optional(),
    paragraphs: z.array(nonblank).min(1).max(15).optional(),
  }), "POST", "ttsEmotion/test", 125_000);

  tool("delete_book", "Delete a book from ReadR by its exact bookUrl.",
    remove, z.strictObject({ bookUrl }), "POST", "book/delete");
  tool("delete_bookmark", "Delete one bookmark by the exact time from readr_list_bookmarks.",
    remove, z.strictObject({ time: long }), "POST", "bookmark/delete");
  tool("delete_sources", "Delete the specified saved book sources by their exact URLs.",
    remove, z.strictObject({ urls: z.array(sourceUrl).min(1) }), "POST", "source/delete");
  tool("delete_replace_rule", "Delete one replacement rule by ID or a batch by IDs.",
    remove, z.strictObject({ id: long.optional(), ids: z.array(long).min(1).optional() })
      .refine(v => (v.id === undefined) !== (v.ids === undefined), "Supply exactly one of id or ids."),
    "POST", "replaceRule/delete");
  tool("delete_txt_toc_rule", "Delete a TXT chapter detection rule by ID.",
    remove, z.strictObject({ id: long }), "POST", "txtTocRule/delete");
  tool("delete_tts_engine", "Delete a saved HTTP speech engine by ID.",
    remove, z.strictObject({ id: long }), "POST", "ttsEngine/delete");
}
