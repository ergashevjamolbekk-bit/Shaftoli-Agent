const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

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

test("Unauthenticated access to users, messages, and notes is denied", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("messages").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("workspace_notes").get());
});

test("UserProfile: owner can create and update city/language; email/createdAt immutable; ghost fields denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Jasur",
      email: "jasur@example.com",
      preferredCity: "Tashkent",
      preferredLanguage: "uz",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Partial update allowed
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredCity: "Samarkand",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Immutable email change rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      email: "hacked@example.com",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Ghost field rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // List users collection denied (PII protection)
  await assertFails(aliceDb.collection("users").get());
});

test("ChatMessages: owner CRUD works; cross-user read/write denied; @DocumentId id key rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_1").set({
      userId: ALICE_UID,
      role: "user",
      content: "Bugungi rejalarimni ayt",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").orderBy("createdAt").get()
  );

  // Extra @DocumentId 'id' field rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_2").set({
      id: "msg_2",
      userId: ALICE_UID,
      role: "model",
      content: "Test",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Future timestamp rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_3").set({
      userId: ALICE_UID,
      role: "user",
      content: "Future",
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Valid model message with attachedFilesJson succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_files").set({
      userId: ALICE_UID,
      role: "model",
      content: "Mana topilgan fayl:",
      toolSummary: "Drive (1)",
      attachmentTitle: "3_mavzu.pdf",
      attachedFilesJson: JSON.stringify([{ id: "f1", name: "3_mavzu.pdf", mimeType: "application/pdf", sizeBytes: 1024 }]),
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Oversized attachedFilesJson (>6000 chars) rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_files_big").set({
      userId: ALICE_UID,
      role: "model",
      content: "Too big",
      attachedFilesJson: "x".repeat(6001),
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Cross-user access denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("messages").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_1").get());
});

test("WorkspaceNotes: owner CRUD works and cross-user access is denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("workspace_notes").doc("note_1").set({
      userId: ALICE_UID,
      title: "Shartnoma PDF tahlili",
      summary: "Asosiy bandlar va muddatlar...",
      sourceType: "drive",
      sourceRef: "shartnoma.pdf",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("workspace_notes").get()
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("workspace_notes").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("workspace_notes").doc("note_1").delete());
});
