#!/usr/bin/env node
import path from "node:path";
import { fileURLToPath } from "node:url";
import { readAndValidateFixture } from "./validate_quiz_fixture.mjs";

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const DEFAULT_FIXTURE = path.join(SCRIPT_DIR, "quiz-100-v1.json");
const LABELS = ["A", "B", "C", "D"];
const PAGE_SIZE = 100;
const TOKEN_ENV = "ENGLOW3_ADMIN_API_TOKEN";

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

function parseArguments(args) {
  const options = { fixturePath: DEFAULT_FIXTURE, mode: "dry-run", submitForReview: false, baseUrl: null };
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
  if (options.submitForReview && options.mode !== "apply") {
    throw new Error("--submit-for-review requires --apply.");
  }
  if (options.mode !== "dry-run" && options.mode !== "api-dry-run" && options.mode !== "apply") {
    throw new Error("Invalid import mode.");
  }
  return options;
}

function printHelp() {
  console.log([
    "Usage: node import_quiz_fixture.mjs [fixture.json] [mode] [options]",
    "",
    "Modes (default is offline --dry-run):",
    "  --dry-run             Validate and print the create plan; makes no API request.",
    "  --api-dry-run         Search the backend by title/slug; sends GET requests only.",
    "  --apply               Create a new draft through POST /api/admin/quizzes/authoring.",
    "  --submit-for-review   After creation, call POST /api/admin/quizzes/{id}/submit-for-review.",
    "",
    "Options:",
    "  --base-url URL        Backend base URL (or ENGLOW3_API_BASE_URL; default localhost:8080).",
    "  --help                Show this help.",
    "",
    "API modes require a Staff/Admin bearer token in " + TOKEN_ENV + "."
  ].join("\n"));
}

function requireToken() {
  const token = process.env[TOKEN_ENV]?.trim();
  if (!token) throw new Error("Set " + TOKEN_ENV + " to a valid Staff/Admin bearer token before using an API mode.");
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

async function apiRequest(baseUrl, token, route, init = {}) {
  const response = await fetch(baseUrl + route, {
    ...init,
    headers: {
      Accept: "application/json",
      Authorization: "Bearer " + token,
      ...(init.body ? { "Content-Type": "application/json" } : {}),
      ...init.headers
    },
    signal: AbortSignal.timeout(30000)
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

async function findRemoteQuiz(baseUrl, token, title, slug) {
  let page = 0;
  let totalPages = 1;
  while (page < totalPages) {
    const query = new URLSearchParams({ title, page: String(page), size: String(PAGE_SIZE) });
    const result = await apiRequest(baseUrl, token, "/api/admin/quizzes?" + query.toString());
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

async function run(options) {
  if (options.help) {
    printHelp();
    return 0;
  }

  const { fixture, report, filePath } = readAndValidateFixture(options.fixturePath);
  const payload = buildAuthoringRequest(fixture);

  console.log("Fixture valid: " + filePath);
  console.log(report.questionCount + " questions, " + report.choiceCount + " choices, " + report.explanationCount + " explanations.");
  console.log("Stable slug: " + fixture.metadata.slug + "; payload maps each answer key to exactly one correct option.");

  if (options.mode === "dry-run") {
    console.log("Offline dry-run: would search GET /api/admin/quizzes and, if the slug is absent, POST /api/admin/quizzes/authoring as a draft.");
    console.log("No API request or write was made. Use --api-dry-run to check the slug remotely.");
    return 0;
  }

  const baseUrl = normalizeBaseUrl(options.baseUrl ?? process.env.ENGLOW3_API_BASE_URL ?? "http://localhost:8080");
  const token = requireToken();
  const existing = await findRemoteQuiz(baseUrl, token, fixture.metadata.title, fixture.metadata.slug);
  const plan = planQuizImport(existing);
  if (plan.action === "skip") {
    console.log(describeExisting(existing));
    return 0;
  }

  if (options.mode === "api-dry-run") {
    console.log("API dry-run: slug was not found in the authoring list; would POST /api/admin/quizzes/authoring as a draft.");
    console.log("Only GET requests were made. No content was written.");
    return 0;
  }

  let created;
  try {
    created = await apiRequest(baseUrl, token, "/api/admin/quizzes/authoring", {
      method: "POST",
      body: JSON.stringify(payload)
    });
  } catch (error) {
    if (error instanceof ApiError && error.status === 409) {
      const raced = await findRemoteQuiz(baseUrl, token, fixture.metadata.title, fixture.metadata.slug);
      if (raced) {
        console.log("Another import created the same slug; " + describeExisting(raced));
        return 0;
      }
    }
    throw error;
  }

  if (!created || typeof created.id !== "string") {
    throw new Error("Authoring create response did not include an id; check the authoring list before retrying.");
  }
  console.log("Created draft " + created.id + " (status " + created.status + ").");

  if (options.submitForReview) {
    const review = await apiRequest(baseUrl, token, "/api/admin/quizzes/" + encodeURIComponent(created.id) + "/submit-for-review", { method: "POST" });
    console.log("Submitted for review (status " + review?.status + "). An Admin must review and approve it; this tool does not publish.");
  } else {
    console.log("Draft saved. Use the normal review workflow when it is ready.");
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