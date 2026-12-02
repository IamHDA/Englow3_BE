import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import path from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import test from "node:test";

import {
  buildAuthoringRequest,
  findQuizBySlug,
  planQuizImport
} from "../import_quiz_fixture.mjs";

const directory = path.dirname(fileURLToPath(import.meta.url));
const fixturePath = path.join(directory, "../quiz-100-v1.json");
const scriptPath = path.join(directory, "../import_quiz_fixture.mjs");
const fixture = JSON.parse(readFileSync(fixturePath, "utf8"));

test("authoring payload maps 100 answer keys to 100 single-correct MCQs", () => {
  const payload = buildAuthoringRequest(fixture);
  assert.equal(payload.version, null);
  assert.equal(payload.metadata.slug, fixture.metadata.slug);
  assert.equal(payload.content.questions.length, 100);

  let optionCount = 0;
  let correctCount = 0;
  payload.content.questions.forEach((question, index) => {
    assert.equal(question.questionType, "MULTIPLE_CHOICE");
    assert.equal(question.points, 1);
    assert.deepEqual(question.options.map((option) => option.label), ["A", "B", "C", "D"]);
    assert.equal(question.options.filter((option) => option.correct).length, 1);
    assert.equal(question.options.find((option) => option.correct).label, fixture.questions[index].answer);
    optionCount += question.options.length;
    correctCount += question.options.filter((option) => option.correct).length;
  });
  assert.equal(optionCount, 400);
  assert.equal(correctCount, 100);
});

test("a missing stable slug plans one POST to the real authoring endpoint", () => {
  assert.deepEqual(planQuizImport(null), {
    action: "create",
    method: "POST",
    route: "/api/admin/quizzes/authoring"
  });
});

test("every existing status is a skip, including published content", () => {
  for (const status of ["DRAFT", "PENDING_REVIEW", "REJECTED", "PUBLISHED", "ARCHIVED"]) {
    assert.deepEqual(planQuizImport({ id: "quiz-id", slug: fixture.metadata.slug, status }), {
      action: "skip",
      id: "quiz-id",
      status
    });
  }
});

test("slug lookup requires exact slug even when a title is similar", () => {
  const items = [
    { id: "other", slug: "englow-knowledge-check-b1-100-v1-copy", status: "DRAFT" },
    { id: "same", slug: fixture.metadata.slug, status: "PUBLISHED" }
  ];
  assert.equal(findQuizBySlug(items, fixture.metadata.slug).id, "same");
  assert.equal(findQuizBySlug(items, "missing"), null);
});

test("offline dry-run validates and makes no authenticated API request", () => {
  const result = spawnSync(process.execPath, [scriptPath, "--dry-run"], {
    encoding: "utf8",
    env: { ...process.env, ENGLOW3_ADMIN_API_TOKEN: "" }
  });
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /No API request or write was made/u);
});

test("API dry-run refuses to connect when the bearer token is missing", () => {
  const result = spawnSync(process.execPath, [scriptPath, "--api-dry-run"], {
    encoding: "utf8",
    env: { ...process.env, ENGLOW3_ADMIN_API_TOKEN: "" }
  });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /Set ENGLOW3_ADMIN_API_TOKEN/u);
});