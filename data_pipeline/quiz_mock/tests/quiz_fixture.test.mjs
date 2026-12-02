import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";

import {
  QuizFixtureValidationError,
  validateQuizFixture
} from "../validate_quiz_fixture.mjs";

const directory = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(directory, "../quiz-100-v1.json"), "utf8"));

test("the versioned fixture has the required 100-question distribution", () => {
  const report = validateQuizFixture(fixture);
  assert.equal(report.questionCount, 100);
  assert.equal(report.choiceCount, 400);
  assert.equal(report.explanationCount, 100);
  assert.deepEqual(report.areas, { VOCABULARY: 40, GRAMMAR: 40, READING: 20 });
  assert.deepEqual(report.vocabularyContexts, { WORK: 14, TRAVEL: 13, EVERYDAY: 13 });
});

test("every answer key maps to exactly one of four A-D choices", () => {
  for (const question of fixture.questions) {
    assert.deepEqual(Object.keys(question.choices).sort(), ["A", "B", "C", "D"]);
    assert.ok(question.choices[question.answer]);
  }
});

test("rejects a missing choice", () => {
  const changed = structuredClone(fixture);
  delete changed.questions[0].choices.D;
  assert.throws(() => validateQuizFixture(changed), (error) => {
    assert.ok(error instanceof QuizFixtureValidationError);
    assert.ok(error.errors.some((message) => message.includes("exactly four")));
    return true;
  });
});

test("rejects a duplicate question stem", () => {
  const changed = structuredClone(fixture);
  changed.questions[1].prompt = changed.questions[0].prompt;
  assert.throws(() => validateQuizFixture(changed), (error) => {
    assert.ok(error instanceof QuizFixtureValidationError);
    assert.ok(error.errors.some((message) => message.includes("repeats stem")));
    return true;
  });
});

test("rejects a non-Vietnamese explanation", () => {
  const changed = structuredClone(fixture);
  changed.questions[4].explanation = "The deadline is the final date for sending the proposal.";
  assert.throws(() => validateQuizFixture(changed), (error) => {
    assert.ok(error instanceof QuizFixtureValidationError);
    assert.ok(error.errors.some((message) => message.includes("Vietnamese diacritics")));
    return true;
  });
});

test("rejects a reading question without a supplied reading source", () => {
  const changed = structuredClone(fixture);
  changed.questions.find((question) => question.area === "READING").prompt = "Where does the event take place?";
  assert.throws(() => validateQuizFixture(changed), (error) => {
    assert.ok(error instanceof QuizFixtureValidationError);
    assert.ok(error.errors.some((message) => message.includes("email, notice, or message")));
    return true;
  });
});

test("rejects a fixture that presents itself as official TOEIC material", () => {
  const changed = structuredClone(fixture);
  changed.metadata.title = "Official TOEIC Test";
  assert.throws(() => validateQuizFixture(changed), (error) => {
    assert.ok(error instanceof QuizFixtureValidationError);
    assert.ok(error.errors.some((message) => message.includes("must not present")));
    return true;
  });
});

test("rejects two identical choices in one question", () => {
  const changed = structuredClone(fixture);
  changed.questions[0].choices.C = changed.questions[0].choices.B;
  assert.throws(() => validateQuizFixture(changed), (error) => {
    assert.ok(error instanceof QuizFixtureValidationError);
    assert.ok(error.errors.some((message) => message.includes("duplicate option text")));
    return true;
  });
});