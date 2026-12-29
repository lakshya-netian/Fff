const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write any user collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("memories").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("lessons").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("messages").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1").set({
      userId: ALICE_UID,
      content: "Should fail",
      category: "FACT",
      source: "MANUAL",
      active: true,
      recallCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Owner can create, update, increment, list, and delete memories", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);
  const memRef = aliceDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1");

  await assertSucceeds(
    memRef.set({
      userId: ALICE_UID,
      content: "I prefer concise bullet points.",
      category: "PREFERENCE",
      source: "AUTO",
      active: true,
      recallCount: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // List matches repository query
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("memories").orderBy("updatedAt", "desc").get()
  );

  // Edit action
  await assertSucceeds(
    memRef.update({
      content: "Always use 3 concise bullets max.",
      category: "INSTRUCTION",
      active: true,
      updatedAt: updated,
    })
  );

  // Increment recallCount action
  await assertSucceeds(
    memRef.update({
      recallCount: 2,
      updatedAt: updated,
    })
  );

  // Reject ghost field / @DocumentId field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_2").set({
      id: "mem_2",
      userId: ALICE_UID,
      content: "Has forbidden id",
      category: "FACT",
      source: "MANUAL",
      active: true,
      recallCount: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject immutable createdAt modification
  await assertFails(
    memRef.update({
      createdAt: updated,
      updatedAt: updated,
    })
  );

  // Reject future timestamp
  await assertFails(
    memRef.update({
      recallCount: 3,
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  await assertSucceeds(memRef.delete());
});

test("Owner can create, update, reinforce, and isolate mistake lessons", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);
  const lessonRef = aliceDb.collection("users").doc(ALICE_UID).collection("lessons").doc("lesson_1");

  await assertSucceeds(
    lessonRef.set({
      userId: ALICE_UID,
      mistake: "Used overly formal tone when asked for quick help.",
      correction: "Keep responses friendly, direct, and under 4 sentences.",
      category: "TONE",
      severity: "IMPORTANT",
      source: "FLAGGED",
      active: true,
      appliedCount: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Cross-user isolation
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("lessons").doc("lesson_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("lessons").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("lessons").doc("lesson_1").update({
      appliedCount: 5,
      updatedAt: updated,
    })
  );

  // Invalid severity fails
  await assertFails(
    lessonRef.update({
      severity: "UNKNOWN",
      updatedAt: updated,
    })
  );

  // Reinforce action succeeds
  await assertSucceeds(
    lessonRef.update({
      appliedCount: 1,
      updatedAt: updated,
    })
  );
});

test("Owner can manage user profile and chat messages safely", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  const profileRef = aliceDb.collection("users").doc(ALICE_UID);
  await assertSucceeds(
    profileRef.set({
      userId: ALICE_UID,
      displayName: "Alice",
      email: "alice@example.com",
      autoCaptureMemories: true,
      autoLearnMistakes: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("users").get());

  await assertSucceeds(
    profileRef.update({
      autoCaptureMemories: false,
      updatedAt: updated,
    })
  );

  const msgRef = aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_1");
  await assertSucceeds(
    msgRef.set({
      userId: ALICE_UID,
      role: "ASSISTANT",
      content: "Here is your answer.",
      capturedMemoryLabels: [],
      capturedLessonLabels: [],
      flaggedMistake: false,
      createdAt: created,
    })
  );

  // Flag mistake action succeeds
  await assertSucceeds(
    msgRef.update({
      flaggedMistake: true,
    })
  );

  // Mutating content or role on message fails
  await assertFails(
    msgRef.update({
      content: "Tampered text",
    })
  );
  await assertFails(
    msgRef.update({
      role: "USER",
    })
  );
});
