import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { unlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { randomUUID } from "node:crypto";
import test from "node:test";

import {
  loadSupabaseAuthConfig,
  normalizeSupabaseAuthUrl,
  parseArguments,
  promptLine,
  run,
  signInWithPassword
} from "../import_quiz_fixture.mjs";

async function withAuthEnv(contents, action) {
  const filePath = path.join(tmpdir(), "englow-quiz-auth-" + randomUUID() + ".env");
  await writeFile(filePath, contents, { encoding: "utf8" });
  try {
    return await action(filePath);
  } finally {
    await unlink(filePath);
  }
}

function emptyPage() {
  return { items: [], page: 0, size: 100, totalItems: 0, totalPages: 0 };
}

function response(payload, status = 200) {
  return new Response(JSON.stringify(payload), { status, headers: { "Content-Type": "application/json" } });
}

function captureLogger() {
  const messages = [];
  return { messages, log: (message) => messages.push(String(message)) };
}

class FakeTerminal extends EventEmitter {
  constructor(paused = true) {
    super();
    this.isTTY = true;
    this.isRaw = false;
    this.paused = paused;
    this.rawStates = [];
  }

  setRawMode(value) {
    this.isRaw = value;
    this.rawStates.push(value);
  }

  setEncoding() {}

  isPaused() {
    return this.paused;
  }

  pause() {
    this.paused = true;
    return this;
  }

  resume() {
    this.paused = false;
    return this;
  }
}

test("login CLI flags require an auth env file and an API mode", () => {
  const options = parseArguments(["--login", "--auth-env", ".env.local", "--apply"]);
  assert.equal(options.login, true);
  assert.equal(options.mode, "apply");
  assert.equal(options.authEnvPath, path.resolve(".env.local"));
  assert.throws(() => parseArguments(["--login", "--apply"]), /--auth-env PATH/u);
  assert.throws(() => parseArguments(["--login", "--auth-env", ".env.local"]), /--api-dry-run or --apply/u);
  assert.throws(() => parseArguments(["--auth-env", ".env.local", "--api-dry-run"]), /requires --login/u);
});

test("Supabase Auth URL uses the password endpoint and rejects remote HTTP", () => {
  assert.equal(
    normalizeSupabaseAuthUrl("https://project.supabase.co/"),
    "https://project.supabase.co/auth/v1/token?grant_type=password"
  );
  assert.equal(
    normalizeSupabaseAuthUrl("https://self-hosted.example/auth/v1"),
    "https://self-hosted.example/auth/v1/token?grant_type=password"
  );
  assert.equal(
    normalizeSupabaseAuthUrl("http://127.0.0.1:54321"),
    "http://127.0.0.1:54321/auth/v1/token?grant_type=password"
  );
  assert.throws(() => normalizeSupabaseAuthUrl("http://supabase.example"), /HTTPS/u);
});

test("auth env loads only the publishable or legacy anon key", async () => {
  await withAuthEnv(
    [
      "NEXT_PUBLIC_SUPABASE_URL=https://project.supabase.co",
      "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY=sb_publishable_test",
      "SUPABASE_SERVICE_ROLE_KEY=unused-test-secret"
    ].join("\n"),
    async (filePath) => {
      const config = await loadSupabaseAuthConfig(filePath);
      assert.equal(config.authUrl, "https://project.supabase.co/auth/v1/token?grant_type=password");
      assert.equal(config.apiKey, "sb_publishable_test");
    }
  );
  await withAuthEnv(
    [
      "NEXT_PUBLIC_SUPABASE_URL=https://project.supabase.co",
      "NEXT_PUBLIC_SUPABASE_ANON_KEY=legacy-anon-test"
    ].join("\n"),
    async (filePath) => {
      assert.equal((await loadSupabaseAuthConfig(filePath)).apiKey, "legacy-anon-test");
    }
  );
});

test("auth env refuses secret and service-role keys", async () => {
  const serviceRoleJwt = "header." + Buffer.from(JSON.stringify({ role: "service_role" })).toString("base64url") + ".signature";
  for (const key of ["sb_secret_test", serviceRoleJwt]) {
    await withAuthEnv(
      ["NEXT_PUBLIC_SUPABASE_URL=https://project.supabase.co", "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY=" + key].join("\n"),
      async (filePath) => {
        await assert.rejects(loadSupabaseAuthConfig(filePath), /service-role and secret keys are not allowed/u);
      }
    );
  }
});

test("hidden terminal prompt never echoes a password and restores raw and paused state", async () => {
  const input = new FakeTerminal(true);
  let output = "";
  const prompt = promptLine("Supabase password: ", {
    hidden: true,
    input,
    output: { write: (chunk) => { output += chunk; } }
  });
  input.emit("data", "s3cre");
  input.emit("data", "\u007f");
  input.emit("data", "et\r\n");

  assert.equal(await prompt, "s3cret");
  assert.equal(output, "Supabase password: \n");
  assert.deepEqual(input.rawStates, [true, false]);
  assert.equal(input.isPaused(), true);
});

test("terminal EOF rejects a hidden prompt and restores terminal state", async () => {
  const input = new FakeTerminal(true);
  let output = "";
  const prompt = promptLine("Supabase password: ", {
    hidden: true,
    input,
    output: { write: (chunk) => { output += chunk; } }
  });
  input.emit("end");

  await assert.rejects(prompt, /Terminal input closed/u);
  assert.equal(output, "Supabase password: \n");
  assert.deepEqual(input.rawStates, [true, false]);
  assert.equal(input.isPaused(), true);
});

test("password sign-in sends credentials to Auth with the apikey header and returns only access token", async () => {
  let request;
  const token = await signInWithPassword(
    { authUrl: "https://project.supabase.co/auth/v1/token?grant_type=password", apiKey: "sb_publishable_test" },
    { email: " staff@example.test ", password: "test-password" },
    async (url, init) => {
      request = { url, init };
      return response({ access_token: "memory-only-token", refresh_token: "refresh-not-used" });
    }
  );

  assert.equal(token, "memory-only-token");
  assert.equal(request.url, "https://project.supabase.co/auth/v1/token?grant_type=password");
  assert.equal(request.init.method, "POST");
  assert.equal(request.init.headers.apikey, "sb_publishable_test");
  assert.equal(request.init.redirect, "error");
  assert.deepEqual(JSON.parse(request.init.body), { email: "staff@example.test", password: "test-password" });
});

test("invalid password response does not reveal credentials", async () => {
  await assert.rejects(
    signInWithPassword(
      { authUrl: "https://project.supabase.co/auth/v1/token?grant_type=password", apiKey: "sb_publishable_test" },
      { email: "staff@example.test", password: "test-password" },
      async () => response({ message: "invalid credentials for staff@example.test and test-password" }, 400)
    ),
    (error) => {
      assert.match(error.message, /Supabase sign-in failed/u);
      assert.doesNotMatch(error.message, /staff@example\.test|test-password/u);
      return true;
    }
  );
});

test("login apply uses the access token in memory and does not print credentials or session tokens", async () => {
  await withAuthEnv(
    [
      "NEXT_PUBLIC_SUPABASE_URL=https://project.supabase.co",
      "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY=sb_publishable_test"
    ].join("\n"),
    async (authEnvPath) => {
      const options = parseArguments([
        "--login",
        "--auth-env",
        authEnvPath,
        "--base-url",
        "http://backend.test",
        "--apply",
        "--submit-for-review"
      ]);
      const logger = captureLogger();
      const calls = [];
      const accessToken = "memory-only-user-access-token";
      const password = "not-for-output";
      const fetchImpl = async (url, init) => {
        calls.push({ url: String(url), init });
        if (String(url).startsWith("https://project.supabase.co/auth/v1/token")) {
          return response({ access_token: accessToken, refresh_token: "unused-refresh-token" });
        }
        if ((init.method ?? "GET") === "GET") return response(emptyPage());
        if (String(url) === "http://backend.test/api/admin/quizzes/authoring") {
          return response({ id: "created-id", status: "DRAFT" }, 201);
        }
        if (String(url) === "http://backend.test/api/admin/quizzes/created-id/submit-for-review") {
          return response({ id: "created-id", status: "PENDING_REVIEW" });
        }
        return response({ code: "NOT_FOUND" }, 404);
      };

      const result = await run(options, {
        fetchImpl,
        logger,
        promptCredentials: async () => ({ email: "staff@example.test", password })
      });

      assert.equal(result, 0);
      assert.deepEqual(calls.map((call) => call.init.method ?? "GET"), ["POST", "GET", "POST", "POST"]);
      assert.equal(calls[0].init.headers.apikey, "sb_publishable_test");
      assert.equal(calls[1].init.headers.Authorization, "Bearer " + accessToken);
      assert.equal(calls[2].init.headers.Authorization, "Bearer " + accessToken);
      assert.match(logger.messages.join("\n"), /Submitted for review/u);
      assert.doesNotMatch(logger.messages.join("\n"), /not-for-output|memory-only-user-access-token|unused-refresh-token/u);
    }
  );
});

test("login API dry-run signs in but only reads the backend authoring API", async () => {
  await withAuthEnv(
    [
      "NEXT_PUBLIC_SUPABASE_URL=https://project.supabase.co",
      "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY=sb_publishable_test"
    ].join("\n"),
    async (authEnvPath) => {
      const options = parseArguments([
        "--login",
        "--auth-env",
        authEnvPath,
        "--base-url",
        "http://backend.test",
        "--api-dry-run"
      ]);
      const logger = captureLogger();
      const calls = [];
      await run(options, {
        logger,
        promptCredentials: async () => ({ email: "staff@example.test", password: "not-for-output" }),
        fetchImpl: async (url, init) => {
          calls.push({ url: String(url), init });
          if (String(url).startsWith("https://project.supabase.co/auth/v1/token")) {
            return response({ access_token: "memory-only-user-access-token" });
          }
          return response(emptyPage());
        }
      });
      assert.deepEqual(calls.map((call) => call.init.method ?? "GET"), ["POST", "GET"]);
      assert.ok(calls[1].url.startsWith("http://backend.test/api/admin/quizzes?"));
      assert.match(logger.messages.join("\n"), /Only GET requests were made to the backend authoring API/u);
      assert.match(logger.messages.join("\n"), /no quiz content was written/u);
      assert.doesNotMatch(logger.messages.join("\n"), /not-for-output|memory-only-user-access-token/u);
    }
  );
});

test("invalid Supabase credentials cause no backend API read or write", async () => {
  await withAuthEnv(
    [
      "NEXT_PUBLIC_SUPABASE_URL=https://project.supabase.co",
      "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY=sb_publishable_test"
    ].join("\n"),
    async (authEnvPath) => {
      const options = parseArguments(["--login", "--auth-env", authEnvPath, "--base-url", "http://backend.test", "--apply"]);
      const logger = captureLogger();
      const calls = [];
      await assert.rejects(
        run(options, {
          logger,
          promptCredentials: async () => ({ email: "staff@example.test", password: "not-for-output" }),
          fetchImpl: async (url, init) => {
            calls.push({ url: String(url), init });
            return response({ message: "invalid credentials" }, 400);
          }
        }),
        /Supabase sign-in failed/u
      );
      assert.equal(calls.length, 1);
      assert.match(calls[0].url, /\/auth\/v1\/token\?grant_type=password$/u);
      assert.equal(calls[0].init.method, "POST");
      assert.doesNotMatch(logger.messages.join("\n"), /staff@example\.test|not-for-output/u);
      assert.ok(calls.every((call) => !call.url.startsWith("http://backend.test")));
    }
  );
});
