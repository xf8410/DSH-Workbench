// A router's relayed upstream refusal (patch 23) and the Meta Muse family rows, end to end through the
// real OwcProfilesAdapter against fake chat-completions endpoints.
//
// OpenRouter hides the upstream reason in `error.metadata.raw` and answers with its own message
// ("Provider returned error"), so before patch 23 every such failure was classified by the router's
// status alone: a region block (403) became AUTH and the app told the user to fix a key that works.
// These tests pin the diagnosis (REGION_BLOCKED vs MODEL_NOT_AVAILABLE vs AUTH) and the family facts
// the Muse rows add (input modalities, reasoning levels, default level).
//   DSH_STAGE_NM=<WORK_DIR>/stage/node_modules node --test js/test/provider-region-block.test.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { existsSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const AGENT = resolve(dirname(fileURLToPath(import.meta.url)), '../..')
const STAGE = resolve(process.env.DSH_STAGE_NM ?? join(AGENT, 'toolchains/out/engine-build/stage/node_modules'))
// A built stage tree is the normal target; fall back to the engine the app runs so the test also works
// on a device that has no toolchains/ checkout (DSH_ENGINE_NM points at the installed tree).
const NM = existsSync(join(STAGE, '@snnh/dsh-llm-service-lite/lib/index.js')) ? STAGE : resolve(process.env.DSH_ENGINE_NM ?? STAGE)
const { OwcProfilesAdapter, ConcurrencyLimiter, resolveProfiles } = await import(pathToFileURL(join(NM, '@snnh/dsh-llm-service-lite/lib/index.js')).href)

const USER = { role: 'user', content: [{ type: 'text', text: 'hi' }] }

/** OpenRouter's envelope for a model its provider refuses for the caller's region. */
const REGION_BODY = { error: { message: 'Provider returned error', code: 403, metadata: { raw: 'This model is not available in your region.', provider_name: 'Meta', is_byok: false } } }
/** Patch 18's case: the key is fine, the account may not use the model (DashScope). */
const DENIED_BODY = { error: { message: 'Model.AccessDenied: You have no access to this model', code: 403, type: 'access_denied' } }
/** A bare 403: neither a region block nor a model-access complaint. */
const BARE_403 = { error: { message: 'Forbidden', code: 403 } }

/** An endpoint answering every request with [body] and [status]. */
async function endpoint(status, body) {
  const server = createServer((req, res) => {
    req.resume()
    req.on('end', () => {
      res.writeHead(status, { 'content-type': 'application/json' })
      res.end(JSON.stringify(body))
    })
  })
  await new Promise(r => server.listen(0, '127.0.0.1', r))
  return { base: `http://127.0.0.1:${server.address().port}/v1`, close: () => { server.closeAllConnections(); return new Promise(r => server.close(r)) } }
}

/** One route with [models] and an adapter over it. */
function adapterFor(base, models) {
  const profiles = resolveProfiles({ p: { interfaceType: 'openai-chat-completions', baseURL: base, apiKey: 'sk-test', models } })
  const limiter = new ConcurrencyLimiter(2)
  return new OwcProfilesAdapter({ profiles: () => profiles, limiter: () => limiter, resolveApiKey: async p => p.apiKey })
}

/** The classified failure one turn raises. */
async function failureOf(base, model = 'meta/muse-ember-1.1:free') {
  const adapter = adapterFor(base, [{ id: model }])
  try {
    for await (const _ of adapter.stream({ provider: 'p', model, messages: [USER] })) { /* drain */ }
  } catch (error) {
    return error
  }
  assert.fail('the turn was expected to fail')
}

test('a relayed region block is REGION_BLOCKED and says the key is fine', async () => {
  const srv = await endpoint(403, REGION_BODY)
  try {
    const error = await failureOf(srv.base)
    assert.equal(error.code, 'REGION_BLOCKED')
    assert.match(error.message, /region/iu)
    assert.match(error.message, /key is valid/iu)
    // The relayed upstream sentence is what identifies the failure; it must survive into the message.
    assert.match(error.message, /not available in your region/iu)
  } finally { await srv.close() }
})

test('a 403 about model access stays MODEL_NOT_AVAILABLE (patch 18)', async () => {
  const srv = await endpoint(403, DENIED_BODY)
  try {
    assert.equal((await failureOf(srv.base)).code, 'MODEL_NOT_AVAILABLE')
  } finally { await srv.close() }
})

test('a 403 that names neither stays AUTH', async () => {
  const srv = await endpoint(403, BARE_403)
  try {
    assert.equal((await failureOf(srv.base)).code, 'AUTH')
  } finally { await srv.close() }
})

test('the Muse family supplies modalities and reasoning levels', async () => {
  const adapter = adapterFor('http://127.0.0.1:1/v1', [
    { id: 'meta/muse-ember-1.1:free' },
    { id: 'meta/muse-glimmer-30b' },
    { id: 'some/unknown-model' }
  ])
  const ember = await adapter.resolveModel('p', 'meta/muse-ember-1.1:free')
  assert.deepEqual(ember.inputModalities, ['text', 'image', 'video'])
  assert.deepEqual(ember.outputModalities, ['text'])
  assert.deepEqual(ember.reasoning.efforts.map(e => e.id), ['minimal', 'low', 'medium', 'high', 'xhigh', 'max'])
  assert.equal(ember.reasoning.defaultEffort, 'max')

  const glimmer = await adapter.resolveModel('p', 'meta/muse-glimmer-30b')
  assert.deepEqual(glimmer.inputModalities, ['text', 'image'])
  assert.deepEqual(glimmer.reasoning.efforts.map(e => e.id), ['low', 'medium', 'high', 'xhigh'])
  assert.equal(glimmer.reasoning.defaultEffort, 'medium')

  // An id no rule matches keeps reporting nothing, so the rows above are not a catch-all.
  const unknown = await adapter.resolveModel('p', 'some/unknown-model')
  assert.equal(unknown.reasoning, undefined)
})