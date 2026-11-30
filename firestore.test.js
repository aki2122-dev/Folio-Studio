const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_folio_123";
const BOB_UID = "bob_folio_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validBookPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "A Wizard of Earthsea",
    authors: ["Ursula K. Le Guin"],
    series: "Earthsea Cycle",
    seriesIndex: 1,
    isbn: "9780547773742",
    publisher: "Houghton Mifflin",
    language: "en",
    description: "Ged's journey across the archipelago.",
    tags: ["fantasy", "classic"],
    shelf: "Favorites",
    rating: 5,
    format: "EPUB",
    wordCount: 56000,
    chapterCount: 10,
    readingProgress: 0.4,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validPluginPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    pluginKey: "smarten_punctuation",
    name: "Smarten Punctuation",
    category: "EDITOR_POLISH",
    enabled: true,
    customRecipe: false,
    description: "DOM-safe typographic quote and dash polish.",
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validOpdsPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    name: "Home Calibre Server",
    serverUrl: "https://standardebooks.org/feeds/opds",
    requiresAuth: false,
    bookCountHint: 42,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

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

test("Unauthenticated users cannot read or write any Folio Studio collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/books`).get());
  await assertFails(
    unauthDb.doc(`users/${ALICE_UID}/books/book_1`).set(validBookPayload(ALICE_UID))
  );
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/plugins`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/opdsConnections`).get());
});

test("Authenticated owner: BookRecord create, list, partial update, and delete succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bookRef = aliceDb.doc(`users/${ALICE_UID}/books/book_1`);

  await assertSucceeds(bookRef.set(validBookPayload(ALICE_UID)));
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/books`).get());

  await assertSucceeds(
    bookRef.update({
      rating: 4,
      tags: ["fantasy", "earthsea"],
      lastEditedSummary: "Polished chapter typography",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Immutable createdAt cannot be modified
  await assertFails(
    bookRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Shadow/ghost field injection rejected
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/books/book_2`).set(
      validBookPayload(ALICE_UID, { id: "book_2" })
    )
  );

  // Invalid rating (>5) rejected
  await assertFails(
    bookRef.update({
      rating: 7,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Future timestamp rejected
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/books/book_future`).set(
      validBookPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })
    )
  );

  await assertSucceeds(bookRef.delete());
});

test("Cross-user isolation: Bob cannot read, list, update, or delete Alice's records", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.doc(`users/${ALICE_UID}/books/book_1`).set(validBookPayload(ALICE_UID));
    await db.doc(`users/${ALICE_UID}/plugins/plug_1`).set(validPluginPayload(ALICE_UID));
    await db.doc(`users/${ALICE_UID}/opdsConnections/opds_1`).set(validOpdsPayload(ALICE_UID));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection(`users/${ALICE_UID}/books`).get());
  await assertFails(bobDb.doc(`users/${ALICE_UID}/books/book_1`).get());
  await assertFails(bobDb.doc(`users/${ALICE_UID}/books/book_1`).update({ rating: 1 }));
  await assertFails(bobDb.doc(`users/${ALICE_UID}/books/book_1`).delete());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/plugins`).get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/opdsConnections`).get());
});

test("PluginConfig and OpdsConnection create, update, and schema bounds work", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  const pluginRef = aliceDb.doc(`users/${ALICE_UID}/plugins/plug_1`);
  await assertSucceeds(pluginRef.set(validPluginPayload(ALICE_UID)));
  await assertSucceeds(
    pluginRef.update({
      enabled: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  // Invalid category rejected
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/plugins/plug_bad`).set(
      validPluginPayload(ALICE_UID, { category: "ARBITRARY_EXEC" })
    )
  );

  const opdsRef = aliceDb.doc(`users/${ALICE_UID}/opdsConnections/opds_1`);
  await assertSucceeds(opdsRef.set(validOpdsPayload(ALICE_UID)));
  // Plaintext password shadow field rejected!
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/opdsConnections/opds_secret`).set(
      validOpdsPayload(ALICE_UID, { password: "leaked" })
    )
  );
});
