import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import path from "node:path";

const DEFAULT_FIXTURE = path.join(path.dirname(fileURLToPath(import.meta.url)), "quiz-100-v1.json");
const LABELS = ["A", "B", "C", "D"];
const VIETNAMESE_DIACRITICS = /[ăâđêôơưàáảãạèéẻẽẹìíỉĩịòóỏõọùúủũụỳýỷỹỵĂÂĐÊÔƠƯÀÁẢÃẠÈÉẺẼẸÌÍỈĨỊÒÓỎÕỌÙÚỦŨỤỲÝỶỸỴ]/u;

export class QuizFixtureValidationError extends Error {
  constructor(errors) {
    super("Quiz fixture validation failed.");
    this.name = "QuizFixtureValidationError";
    this.errors = errors;
  }
}

function normalized(value) {
  return value.normalize("NFKC").toLocaleLowerCase("vi").replace(/[^\p{L}\p{N}]+/gu, " ").trim();
}

function countBy(items, key) {
  return items.reduce((counts, item) => {
    const value = item[key];
    counts[value] = (counts[value] ?? 0) + 1;
    return counts;
  }, {});
}

function sameCounts(actual, expected) {
  return Object.keys(expected).every((key) => actual[key] === expected[key])
    && Object.keys(actual).every((key) => expected[key] === actual[key]);
}

export function validateQuizFixture(fixture) {
  const errors = [];
  const add = (message) => errors.push(message);

  if (!fixture || typeof fixture !== "object" || Array.isArray(fixture)) {
    throw new QuizFixtureValidationError(["Root must be a JSON object."]);
  }
  if (fixture.fixtureVersion !== 1) add("fixtureVersion must be 1.");
  if (fixture.fixtureId !== "englow-knowledge-check-b1-100-v1") add("fixtureId is not the expected stable id.");
  if (typeof fixture.description !== "string" || !fixture.description.includes("không phải đề thi TOEIC chính thức")) {
    add("Fixture description must say it is not an official TOEIC exam.");
  }

  const metadata = fixture.metadata;
  if (!metadata || typeof metadata !== "object") {
    add("metadata must be an object.");
  } else {
    if (typeof metadata.slug !== "string" || !/^[a-z0-9]+(?:-[a-z0-9]+)*$/u.test(metadata.slug) || metadata.slug.length > 120) {
      add("metadata.slug must satisfy the backend slug rule (lowercase words separated by hyphens, at most 120 characters).");
    }
    if (typeof metadata.title !== "string" || !metadata.title.trim() || metadata.title.length > 200) add("metadata.title must be non-empty and at most 200 characters.");
    if (typeof metadata.description !== "string" || metadata.description.length > 2000) add("metadata.description must be a string of at most 2000 characters.");
    if (metadata.category !== "MIXED") add("metadata.category must be MIXED for this 100-question set.");
    if (metadata.targetLevel !== "B1") add("metadata.targetLevel must be B1.");
    if (!Number.isInteger(metadata.timeLimitSeconds) || metadata.timeLimitSeconds < 1 || metadata.timeLimitSeconds > 7200) add("metadata.timeLimitSeconds must be from 1 to 7200.");
    if (!Number.isInteger(metadata.passingScorePercent) || metadata.passingScorePercent < 1 || metadata.passingScorePercent > 100) add("metadata.passingScorePercent must be from 1 to 100.");
    if (metadata.certificateType !== null) add("metadata.certificateType must be null; this fixture is general practice.");
    if (metadata.title.toLocaleLowerCase("vi").includes("toeic")) {
      add("Quiz title must not present the fixture as a TOEIC exam.");
    }
    if (!metadata.description.toLocaleLowerCase("vi").includes("không phải đề thi toeic chính thức")) {
      add("Quiz description must clearly state this is not an official TOEIC exam.");
    }
  }

  const questions = fixture.questions;
  if (!Array.isArray(questions)) throw new QuizFixtureValidationError([...errors, "questions must be an array."]);
  if (questions.length !== 100) add("Expected exactly 100 questions; found " + questions.length + ".");
  const areas = countBy(questions, "area");
  const expectedAreas = { VOCABULARY: 40, GRAMMAR: 40, READING: 20 };
  if (!sameCounts(areas, expectedAreas)) add("Area distribution must be exactly 40 vocabulary, 40 grammar, and 20 reading.");

  const vocabulary = questions.filter((question) => question.area === "VOCABULARY");
  const contexts = countBy(vocabulary, "context");
  const expectedContexts = { WORK: 14, TRAVEL: 13, EVERYDAY: 13 };
  if (!sameCounts(contexts, expectedContexts)) add("Vocabulary contexts must be WORK 14, TRAVEL 13, EVERYDAY 13.");

  const seenPrompts = new Map();
  const seenTitles = new Map();
  let choiceCount = 0;
  let explanationCount = 0;

  questions.forEach((question, index) => {
    const row = index + 1;
    if (!question || typeof question !== "object" || Array.isArray(question)) {
      add("Question " + row + " must be an object.");
      return;
    }
    if (!["VOCABULARY", "GRAMMAR", "READING"].includes(question.area)) add("Question " + row + " has an invalid area.");
    if (typeof question.title !== "string" || !question.title.trim() || question.title.length > 200) add("Question " + row + " needs a title of 1 to 200 characters.");
    else {
      const key = normalized(question.title);
      if (seenTitles.has(key)) add("Question " + row + " repeats title from question " + seenTitles.get(key) + ".");
      else seenTitles.set(key, row);
    }

    if (typeof question.prompt !== "string" || !question.prompt.trim()) {
      add("Question " + row + " needs a non-empty prompt.");
    } else {
      const key = normalized(question.prompt);
      if (seenPrompts.has(key)) add("Question " + row + " repeats stem from question " + seenPrompts.get(key) + ".");
      else seenPrompts.set(key, row);
    }
    if (question.area === "READING" && (typeof question.prompt !== "string" || !/^Read the (email|notice|message)\./iu.test(question.prompt))) {
      add("Reading question " + row + " must be based on an email, notice, or message.");
    }
    if (question.area === "VOCABULARY" && !["WORK", "TRAVEL", "EVERYDAY"].includes(question.context)) add("Vocabulary question " + row + " has an invalid context.");
    if (question.area === "GRAMMAR" && question.context !== "GENERAL") add("Grammar question " + row + " must use GENERAL context.");

    const choices = question.choices;
    if (!choices || typeof choices !== "object" || Array.isArray(choices) || LABELS.some((label) => typeof choices[label] !== "string" || !choices[label].trim()) || Object.keys(choices).length !== 4 || Object.keys(choices).some((label) => !LABELS.includes(label))) {
      add("Question " + row + " must have exactly four non-empty choices labeled A, B, C, and D.");
    } else {
      choiceCount += 4;
      const optionTexts = LABELS.map((label) => normalized(choices[label]));
      if (new Set(optionTexts).size !== 4) add("Question " + row + " contains duplicate option text.");
    }
    if (!LABELS.includes(question.answer)) add("Question " + row + " must name exactly one answer key from A-D.");

    if (typeof question.explanation !== "string" || !question.explanation.trim() || question.explanation.length > 2000) {
      add("Question " + row + " needs a non-empty explanation of at most 2000 characters.");
    } else {
      explanationCount += 1;
      if (!VIETNAMESE_DIACRITICS.test(question.explanation)) add("Question " + row + " explanation must contain Vietnamese diacritics.");
    }
  });

  if (fixture.distribution) {
    if (fixture.distribution.VOCABULARY !== expectedAreas.VOCABULARY || fixture.distribution.GRAMMAR !== expectedAreas.GRAMMAR || fixture.distribution.READING !== expectedAreas.READING) {
      add("Declared distribution must match the required 40/40/20 split.");
    }
    const declaredContexts = fixture.distribution.contexts;
    if (!declaredContexts || !sameCounts(declaredContexts, expectedContexts)) add("Declared vocabulary contexts must match 14/13/13.");
  } else {
    add("distribution metadata is required.");
  }
  if (choiceCount !== 400) add("Expected 400 choices; found " + choiceCount + ".");
  if (explanationCount !== 100) add("Expected 100 non-empty explanations; found " + explanationCount + ".");
  if (errors.length) throw new QuizFixtureValidationError(errors);

  return {
    fixtureId: fixture.fixtureId,
    questionCount: questions.length,
    choiceCount,
    explanationCount,
    areas,
    vocabularyContexts: contexts
  };
}

export function readAndValidateFixture(filePath = DEFAULT_FIXTURE) {
  const absolutePath = path.resolve(filePath);
  let fixture;
  try {
    fixture = JSON.parse(readFileSync(absolutePath, "utf8"));
  } catch (error) {
    throw new Error("Cannot read fixture JSON at " + absolutePath + ": " + error.message, { cause: error });
  }
  return { fixture, report: validateQuizFixture(fixture), filePath: absolutePath };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const filePath = process.argv[2] ? path.resolve(process.argv[2]) : DEFAULT_FIXTURE;
  try {
    const { report, filePath: resolvedPath } = readAndValidateFixture(filePath);
    console.log("Valid quiz fixture: " + resolvedPath);
    console.log(JSON.stringify(report, null, 2));
  } catch (error) {
    if (error instanceof QuizFixtureValidationError) {
      console.error(error.errors.map((message) => "- " + message).join("\n"));
    } else {
      console.error(error.message);
    }
    process.exitCode = 1;
  }
}