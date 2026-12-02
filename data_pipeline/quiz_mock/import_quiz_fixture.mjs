#!/usr/bin/env node
import { readFile } from "node:fs/promises";
import path from "node:path";
import { parseEnv } from "node:util";
import { fileURLToPath } from "node:url";
import { readAndValidateFixture } from "./validate_quiz_fixture.mjs";

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const DEFAULT_FIXTURE = path.join(SCRIPT_DIR, "quiz-100-v1.json");
const LABELS = ["A", "B", "C", "D"];
const PAGE_SIZE = 100;
const TOKEN_ENV = "ENGLOW3_ADMIN_API_TOKEN";
const SUPABASE_URL_ENV = "NEXT_PUBLIC_SUPABASE_URL";
const SUPABASE_PUBLISHABLE_KEY_ENV = "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY";
const SUPABASE_LEGACY_ANON_KEY_ENV = "NEXT_PUBLIC_SUPABASE_ANON_KEY";

export class ApiError extends Error {
  constructor(status, code) {
    super("Backend API returned HTTP " + status + (code ? " (" + code + ")" : "") + ".");
    this.name = "ApiError";
    this.status = status;
    this.code = code;
  }
}

export function buildAuthoringRequest(fixture) {
  return {
    version: null,
    metadata: { ...fixture.metadata },
    content: {
      questions: fixture.questions.map((question) => ({
        questionType: "MULTIPLE_CHOICE",
        title: question.title,
        prompt: question.prompt,
        points: 1,
        explanation: question.explanation,
        options: LABELS.map((label) => ({
          label,
          content: question.choices[label],
          correct: question.answer === label
        }))
      }))
    }
  };
}

export function findQuizBySlug(items, slug) {
  if (!Array.isArray(items)) throw new TypeError("Authoring search items must be an array.");
  return items.find((item) => item && item.slug === slug) ?? null;
}

export function planQuizImport(existing) {
  return existing
    ? { action: "skip", id: existing.id, status: existing.status }
    : { action: "create", method: "POST", route: "/api/admin/quizzes/authoring" };
}

export function normalizeSupabaseAuthUrl(value) {
  let parsed;
  try {
    parsed = new URL(value);
  } catch {
    throw new Error("Supabase project URL must be an absolute HTTP(S) URL.");
  }
  const isLoopback = ["localhost", "127.0.0.1", "[::1]"].includes(parsed.hostname);
  if (parsed.protocol !== "https:" && !(parsed.protocol === "http:" && isLoopback)) {
    throw new Error("Supabase Auth must use HTTPS (HTTP is allowed only for localhost).");
  }
  if (parsed.username || parsed.password || parsed.search || parsed.hash) {
    throw new Error("Supabase project URL must not include credentials, a query, or a fragment.");
  }

  let authPath = parsed.pathname.replace(/\/+$/u, "");
  if (!authPath.endsWith("/auth/v1")) authPath += "/auth/v1";
  parsed.pathname = authPath + "/token";
  parsed.search = "";
  parsed.searchParams.set("grant_type", "password");
  return parsed.toString();
}

function isServiceRoleApiKey(value) {
  if (value.startsWith("sb_secret_")) return true;
  const payload = value.split(".")[1];
  if (!payload) return false;
  try {
    return JSON.parse(Buffer.from(payload, "base64url").toString("utf8")).role === "service_role";
  } catch {
    return false;
  }
}

export async function loadSupabaseAuthConfig(authEnvPath) {
  if (!authEnvPath) throw new Error("--login requires --auth-env PATH.");
  let source;
  try {
    source = await readFile(path.resolve(authEnvPath), "utf8");
  } catch {
    throw new Error("Could not read the Supabase auth env file.");
  }
  let env;
  try {
    env = parseEnv(source);
  } catch {
    throw new Error("Could not parse the Supabase auth env file.");
  }

  const projectUrl = env[SUPABASE_URL_ENV]?.trim();
  const apiKey = env[SUPABASE_PUBLISHABLE_KEY_ENV]?.trim() || env[SUPABASE_LEGACY_ANON_KEY_ENV]?.trim();
  if (!projectUrl) throw new Error("Auth env file must define " + SUPABASE_URL_ENV + ".");
  if (!apiKey) {
    throw new Error("Auth env file must define " + SUPABASE_PUBLISHABLE_KEY_ENV + " (or legacy " + SUPABASE_LEGACY_ANON_KEY_ENV + ").");
  }
  if (isServiceRoleApiKey(apiKey)) {
    throw new Error("Use a publishable key or legacy anon key; service-role and secret keys are not allowed.");
  }
  return { authUrl: normalizeSupabaseAuthUrl(projectUrl), apiKey };
}

export async function promptLine(prompt, { hidden = false, input = process.stdin, output = process.stderr } = {}) {
  if (!input.isTTY || typeof input.setRawMode !== "function") {
    throw new Error("Interactive login requires a terminal (TTY).");
  }
  const wasRaw = input.isRaw === true;
  const wasPaused = typeof input.isPaused === "function" ? input.isPaused() : false;
  return new Promise((resolve, reject) => {
    let value = "";
    let settled = false;
    const cleanup = () => {
      input.off("data", onData);
      input.off("end", onEnd);
      input.off("close", onClose);
      try {
        input.setRawMode(wasRaw);
      } catch {
        // Preserve the original prompt outcome if terminal restoration fails.
      }
      if (wasPaused) input.pause?.();
      else input.resume?.();
      output.write("\n");
    };
    const finish = (error) => {
      if (settled) return;
      settled = true;
      cleanup();
      if (error) reject(error);
      else resolve(value);
    };
    const onData = (chunk) => {
      for (const character of String(chunk)) {
        if (settled) break;
        if (character === "\u0003" || character === "\u0004") {
          finish(new Error("Login cancelled."));
          break;
        }
        if (character === "\r" || character === "\n") {
          finish(null);
          break;
        }
        if (character === "\b" || character === "\u007f") {
          value = Array.from(value).slice(0, -1).join("");
          if (!hidden) output.write("\b \b");
          continue;
        }
        if (character.charCodeAt(0) < 0x20) continue;
        value += character;
        if (!hidden) output.write(character);
      }
    };
    const onEnd = () => finish(new Error("Terminal input closed before the prompt completed."));
    const onClose = () => finish(new Error("Terminal input closed before the prompt completed."));

    input.on("data", onData);
    input.once("end", onEnd);
    input.once("close", onClose);
    try {
      input.setRawMode(true);
      input.setEncoding?.("utf8");
      input.resume?.();
      output.write(prompt);
    } catch {
      finish(new Error("Could not open the terminal prompt."));
    }
  });
}

export async function promptForCredentials({ input = process.stdin, output = process.stderr } = {}) {
  const email = (await promptLine("Supabase email: ", { input, output })).trim();
  if (!email) throw new Error("Email is required for Supabase login.");
  const password = await promptLine("Supabase password: ", { hidden: true, input, output });
  if (!password) throw new Error("Password is required for Supabase login.");
  return { email, password };
}

export async function signInWithPassword(config, credentials, fetchImpl = fetch) {
  if (typeof credentials?.email !== "string" || !credentials.email.trim() ||
      typeof credentials.password !== "string" || !credentials.password) {
    throw new Error("Supabase email and password are required.");
  }
  let response;
  try {
    response = await fetchImpl(config.authUrl, {
      method: "POST",
      headers: {
        Accept: "application/json",
        apikey: config.apiKey,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ email: credentials.email.trim(), password: credentials.password }),
      redirect: "error",
      signal: AbortSignal.timeout(30000)
    });
  } catch {
    throw new Error("Could not reach Supabase Auth. Check the project URL and network.");
  }

  if (!response.ok) {
    throw new Error("Supabase sign-in failed (HTTP " + response.status + "). Check the email/password and password-login settings.");
  }
  let payload;
  try {
    payload = await response.json();
  } catch {
    throw new Error("Supabase Auth returned an invalid response.");
  }
  if (typeof payload?.access_token !== "string" || !payload.access_token) {
    throw new Error("Supabase Auth response did not contain an access token.");
  }
  return payload.access_token;
}

export function parseArguments(args) {
  const options = { fixturePath: DEFAULT_FIXTURE, mode: "dry-run", submitForReview: false, baseUrl: null, login: false, authEnvPath: null };
  let modeWasSet = false;
  for (let index = 0; index < args.length; index += 1) {
    const value = args[index];
    if (value === "--help" || value === "-h") options.help = true;
    else if (value === "--dry-run" || value === "--api-dry-run" || value === "--apply") {
      if (modeWasSet) throw new Error("Choose only one of --dry-run, --api-dry-run, or --apply.");
      options.mode = value === "--apply" ? "apply" : value === "--api-dry-run" ? "api-dry-run" : "dry-run";
      modeWasSet = true;
    } else if (value === "--submit-for-review") {
      options.submitForReview = true;
    } else if (value === "--login") {
      options.login = true;
    } else if (value === "--auth-env") {
      index += 1;
      if (!args[index]) throw new Error("--auth-env needs a path.");
      options.authEnvPath = path.resolve(args[index]);
    } else if (value === "--base-url") {
      index += 1;
      if (!args[index]) throw new Error("--base-url needs a URL.");
      options.baseUrl = args[index];
    } else if (value.startsWith("--")) {
      throw new Error("Unknown option: " + value);
    } else if (options.fixturePath === DEFAULT_FIXTURE) {
      options.fixturePath = path.resolve(value);
    } else {
      throw new Error("Only one fixture path is accepted.");
    }
  }
  if (options.help) return options;
  if (options.submitForReview && options.mode !== "apply") {
    throw new Error("--submit-for-review requires --apply.");
  }
  if (options.authEnvPath && !options.login) throw new Error("--auth-env requires --login.");
  if (options.login && options.mode === "dry-run") throw new Error("--login requires --api-dry-run or --apply.");
  if (options.login && !options.authEnvPath) throw new Error("--login requires --auth-env PATH.");
  if (options.mode !== "dry-run" && options.mode !== "api-dry-run" && options.mode !== "apply") {
    throw new Error("Invalid import mode.");
  }
  return options;
}

function printHelp(logger = console) {
  logger.log([
    "Usage: node import_quiz_fixture.mjs [fixture.json] [mode] [options]",
    "",
    "Modes (default is offline --dry-run):",
    "  --dry-run             Validate and print the create plan; makes no API request.",
    "  --api-dry-run         Search the backend by title/slug; sends GET requests only.",
    "  --apply               Create a new draft through POST /api/admin/quizzes/authoring.",
    "  --submit-for-review   After creation, call POST /api/admin/quizzes/{id}/submit-for-review.",
    "  --login               Sign in to Supabase; prompts for email and a hidden password.",
    "",
    "Options:",
    "  --base-url URL        Backend base URL (or ENGLOW3_API_BASE_URL; default localhost:8080).",
    "  --auth-env PATH       Env file with " + SUPABASE_URL_ENV + " and a publishable/anon key; required by --login.",
    "  --help                Show this help.",
    "",
    "API modes use " + TOKEN_ENV + " or --login --auth-env PATH. Login never stores or prints the session token."
  ].join("\n"));
}

function requireToken() {
  const token = process.env[TOKEN_ENV]?.trim();
  if (!token) throw new Error("Set " + TOKEN_ENV + " or use --login --auth-env PATH before using an API mode.");
  if (/\s/u.test(token)) throw new Error(TOKEN_ENV + " must contain the token only, without the Bearer prefix.");
  return token;
}

function normalizeBaseUrl(value) {
  let parsed;
  try {
    parsed = new URL(value);
  } catch {
    throw new Error("Backend base URL must be an absolute HTTP(S) URL.");
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") throw new Error("Backend base URL must use HTTP or HTTPS.");
  if (parsed.search || parsed.hash) throw new Error("Backend base URL must not include a query or fragment.");
  return parsed.toString().replace(/\/+$/u, "");
}

async function apiRequest(baseUrl, token, route, init = {}, fetchImpl = fetch) {
  const response = await fetchImpl(baseUrl + route, {
    ...init,
    headers: {
      Accept: "application/json",
      Authorization: "Bearer " + token,
      ...(init.body ? { "Content-Type": "application/json" } : {}),
      ...init.headers
    },
    signal: AbortSignal.timeout(30000),
    redirect: "error"
  });
  const text = await response.text();
  let payload = null;
  if (text) {
    try {
      payload = JSON.parse(text);
    } catch {
      payload = null;
    }
  }
  if (!response.ok) {
    const code = payload && typeof payload.code === "string" ? payload.code : null;
    throw new ApiError(response.status, code);
  }
  return payload;
}

async function findRemoteQuiz(baseUrl, token, title, slug, fetchImpl = fetch) {
  let page = 0;
  let totalPages = 1;
  while (page < totalPages) {
    const query = new URLSearchParams({ title, page: String(page), size: String(PAGE_SIZE) });
    const result = await apiRequest(baseUrl, token, "/api/admin/quizzes?" + query.toString(), {}, fetchImpl);
    if (!result || !Array.isArray(result.items) || !Number.isInteger(result.totalPages) || result.totalPages < 0) {
      throw new Error("Authoring list response did not match PageResponse {items,page,size,totalItems,totalPages}.");
    }
    const found = findQuizBySlug(result.items, slug);
    if (found) return found;
    totalPages = result.totalPages;
    page += 1;
  }
  return null;
}

function describeExisting(quiz) {
  return "Slug already exists; skipped without reading or changing its content (id " + quiz.id + ", status " + quiz.status + ").";
}

export async function run(options, dependencies = {}) {
  const logger = dependencies.logger ?? console;
  const fetchImpl = dependencies.fetchImpl ?? fetch;
  if (options.help) {
    printHelp(logger);
    return 0;
  }

  const { fixture, report, filePath } = readAndValidateFixture(options.fixturePath);
  const payload = buildAuthoringRequest(fixture);

  logger.log("Fixture valid: " + filePath);
  logger.log(report.questionCount + " questions, " + report.choiceCount + " choices, " + report.explanationCount + " explanations.");
  logger.log("Stable slug: " + fixture.metadata.slug + "; payload maps each answer key to exactly one correct option.");

  if (options.mode === "dry-run") {
    logger.log("Offline dry-run: would search GET /api/admin/quizzes and, if the slug is absent, POST /api/admin/quizzes/authoring as a draft.");
    logger.log("No API request or write was made. Use --api-dry-run to check the slug remotely.");
    return 0;
  }

  const baseUrl = normalizeBaseUrl(options.baseUrl ?? process.env.ENGLOW3_API_BASE_URL ?? "http://localhost:8080");
  let token;
  if (options.login) {
    const config = await loadSupabaseAuthConfig(options.authEnvPath);
    const prompt = dependencies.promptCredentials ?? promptForCredentials;
    const credentials = await prompt(dependencies.promptOptions);
    token = await signInWithPassword(config, credentials, fetchImpl);
    logger.log("Signed in to Supabase Auth; session token stays in memory.");
  } else {
    token = requireToken();
  }
  const existing = await findRemoteQuiz(baseUrl, token, fixture.metadata.title, fixture.metadata.slug, fetchImpl);
  const plan = planQuizImport(existing);
  if (plan.action === "skip") {
    logger.log(describeExisting(existing));
    return 0;
  }

  if (options.mode === "api-dry-run") {
    logger.log("API dry-run: slug was not found in the authoring list; would POST /api/admin/quizzes/authoring as a draft.");
    logger.log("Only GET requests were made to the backend authoring API; no quiz content was written.");
    return 0;
  }

  let created;
  try {
    created = await apiRequest(baseUrl, token, "/api/admin/quizzes/authoring", {
      method: "POST",
      body: JSON.stringify(payload)
    }, fetchImpl);
  } catch (error) {
    if (error instanceof ApiError && error.status === 409) {
      const raced = await findRemoteQuiz(baseUrl, token, fixture.metadata.title, fixture.metadata.slug, fetchImpl);
      if (raced) {
        logger.log("Another import created the same slug; " + describeExisting(raced));
        return 0;
      }
    }
    throw error;
  }

  if (!created || typeof created.id !== "string") {
    throw new Error("Authoring create response did not include an id; check the authoring list before retrying.");
  }
  logger.log("Created draft " + created.id + " (status " + created.status + ").");

  if (options.submitForReview) {
    const review = await apiRequest(baseUrl, token, "/api/admin/quizzes/" + encodeURIComponent(created.id) + "/submit-for-review", { method: "POST" }, fetchImpl);
    logger.log("Submitted for review (status " + review?.status + "). An Admin must review and approve it; this tool does not publish.");
  } else {
    logger.log("Draft saved. Use the normal review workflow when it is ready.");
  }
  return 0;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const options = parseArguments(process.argv.slice(2));
    process.exitCode = await run(options);
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
