import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createServer } from "node:http";
import { once } from "node:events";
import path from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";

import { readFileSync } from "node:fs";

const directory = path.dirname(fileURLToPath(import.meta.url));
const scriptPath = path.join(directory, "../import_quiz_fixture.mjs");
const fixture = JSON.parse(readFileSync(path.join(directory, "../quiz-100-v1.json"), "utf8"));
const token = "test-jwt";

async function withApi(handler, action) {
  const server = createServer(handler);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const address = server.address();
  try {
    return await action("http://127.0.0.1:" + address.port);
  } finally {
    await new Promise((resolve, reject) => {
      server.close((error) => error ? reject(error) : resolve());
    });
  }
}

function runImporter(baseUrl, args) {
  const child = spawn(process.execPath, [scriptPath, ...args], {
    env: {
      ...process.env,
      ENGLOW3_API_BASE_URL: baseUrl,
      ENGLOW3_ADMIN_API_TOKEN: token
    },
    stdio: ["ignore", "pipe", "pipe"]
  });
  let stdout = "";
  let stderr = "";
  child.stdout.setEncoding("utf8").on("data", (chunk) => { stdout += chunk; });
  child.stderr.setEncoding("utf8").on("data", (chunk) => { stderr += chunk; });
  return new Promise((resolve, reject) => {
    child.once("error", reject);
    child.once("close", (code) => resolve({ code, stdout, stderr }));
  });
}

function json(response, status, payload) {
  response.writeHead(status, { "Content-Type": "application/json" });
  response.end(JSON.stringify(payload));
}

function emptyPage() {
  return { items: [], page: 0, size: 100, totalItems: 0, totalPages: 0 };
}

test("API dry-run checks the slug with GET and makes no content write", async () => {
  const calls = [];
  await withApi((request, response) => {
    calls.push({ method: request.method, url: request.url });
    json(response, 200, emptyPage());
  }, async (baseUrl) => {
    const result = await runImporter(baseUrl, ["--api-dry-run"]);
    assert.equal(result.code, 0, result.stderr);
    assert.match(result.stdout, /Only GET requests were made/u);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].method, "GET");
    assert.match(calls[0].url, /^\/api\/admin\/quizzes\?/u);
    assert.equal(new URL("http://localhost" + calls[0].url).searchParams.get("title"), fixture.metadata.title);
  });
});
test("API apply skips an existing published slug and makes no write request", async () => {
  const calls = [];
  await withApi((request, response) => {
    calls.push({ method: request.method, url: request.url, authorization: request.headers.authorization });
    json(response, 200, {
      items: [{ id: "published-id", slug: fixture.metadata.slug, status: "PUBLISHED" }],
      page: 0, size: 100, totalItems: 1, totalPages: 1
    });
  }, async (baseUrl) => {
    const result = await runImporter(baseUrl, ["--apply"]);
    assert.equal(result.code, 0, result.stderr);
    assert.match(result.stdout, /status PUBLISHED/u);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].method, "GET");
    assert.match(calls[0].url, /^\/api\/admin\/quizzes\?/u);
    assert.equal(calls[0].authorization, "Bearer " + token);
  });
});

test("API apply creates one draft with the authoring DTO after the slug search", async () => {
  const calls = [];
  let posted;
  await withApi((request, response) => {
    let body = "";
    request.setEncoding("utf8").on("data", (chunk) => { body += chunk; });
    request.on("end", () => {
      calls.push({ method: request.method, url: request.url, authorization: request.headers.authorization });
      if (request.method === "GET" && request.url.startsWith("/api/admin/quizzes?")) {
        return json(response, 200, emptyPage());
      }
      if (request.method === "POST" && request.url === "/api/admin/quizzes/authoring") {
        posted = JSON.parse(body);
        return json(response, 201, { id: "created-id", version: 0, status: "DRAFT" });
      }
      return json(response, 404, { code: "NOT_FOUND" });
    });
  }, async (baseUrl) => {
    const result = await runImporter(baseUrl, ["--apply"]);
    assert.equal(result.code, 0, result.stderr);
    assert.match(result.stdout, /Created draft created-id \(status DRAFT\)/u);
    assert.deepEqual(calls.map((call) => call.method), ["GET", "POST"]);
    assert.equal(calls[1].url, "/api/admin/quizzes/authoring");
    assert.equal(calls[0].authorization, "Bearer " + token);
    assert.equal(posted.version, null);
    assert.equal(posted.metadata.slug, fixture.metadata.slug);
    assert.equal(posted.content.questions.length, 100);
    assert.equal(posted.content.questions.reduce((sum, question) => sum + question.options.length, 0), 400);
  });
});

test("optional review flag submits the new draft but never approves or publishes it", async () => {
  const calls = [];
  await withApi((request, response) => {
    let body = "";
    request.setEncoding("utf8").on("data", (chunk) => { body += chunk; });
    request.on("end", () => {
      calls.push({ method: request.method, url: request.url });
      if (request.method === "GET") return json(response, 200, emptyPage());
      if (request.url === "/api/admin/quizzes/authoring") return json(response, 201, { id: "review-id", status: "DRAFT" });
      if (request.url === "/api/admin/quizzes/review-id/submit-for-review") return json(response, 200, { id: "review-id", status: "PENDING_REVIEW" });
      return json(response, 404, { code: "NOT_FOUND" });
    });
  }, async (baseUrl) => {
    const result = await runImporter(baseUrl, ["--apply", "--submit-for-review"]);
    assert.equal(result.code, 0, result.stderr);
    assert.match(result.stdout, /Submitted for review/u);
    assert.deepEqual(calls.map((call) => call.method), ["GET", "POST", "POST"]);
    assert.equal(calls[1].url, "/api/admin/quizzes/authoring");
    assert.equal(calls[2].url, "/api/admin/quizzes/review-id/submit-for-review");
    assert.ok(calls.every((call) => !call.url.endsWith("/approve") && !call.url.endsWith("/publish")));
  });
});