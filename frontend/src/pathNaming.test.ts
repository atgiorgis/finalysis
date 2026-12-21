import { readdirSync, readFileSync, statSync } from 'node:fs'
import { dirname, join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from 'vitest'
import { NAME_REST, PRODUCT_NAME, SHORT_NAME } from './brand'

/**
 * Where Corgi runs is its **path** (Cloud, Self-hosted, Local); "tier" is a model's size (docs/plans/phase-9.md §13,
 * §16 "Decided at 9b-1"). This guard fails on "tier" used for a path: the word within a few words of Cloud,
 * Self-hosted or Local, either way round. "Tier" alone, for a model's size, is fine.
 */
const SRC = dirname(fileURLToPath(import.meta.url))
const SELF = fileURLToPath(import.meta.url)

const PATH_WORD = '(?:cloud|self[- ]hosted|local)'
const TIER_FOR_A_PATH = new RegExp(
  `\\b${PATH_WORD}\\b(?:\\W+\\w+){0,3}?\\W+tiers?\\b|\\btiers?\\b(?:\\W+\\w+){0,3}?\\W+${PATH_WORD}\\b`,
  'i',
)

function sourceFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name)
    if (statSync(path).isDirectory()) {
      return sourceFiles(path)
    }
    return /\.(tsx?|css|json)$/.test(name) && path !== SELF ? [path] : []
  })
}

/** The lines of `text` that use "tier" for a path, as `name:line: text`. */
function tierForAPath(name: string, text: string): string[] {
  return text
    .split('\n')
    .flatMap((line, index) => (TIER_FOR_A_PATH.test(line) ? [`${name}:${index + 1}: ${line.trim()}`] : []))
}

test('no file under src/ calls a path a tier', () => {
  const found = sourceFiles(SRC).flatMap((file) => tierForAPath(relative(SRC, file), readFileSync(file, 'utf8')))
  expect(found).toEqual([])
})

test('the guard finds "tier" next to a path, either way round, and leaves model sizes alone', () => {
  for (const line of ['Choose a tier: Cloud or Local', 'the Local tier', 'Self-hosted tier', 'tiers: cloud, local',
    'The cloud model tier']) {
    expect(tierForAPath('x', line), line).toHaveLength(1)
  }
  for (const line of ['the standard tier and the deep tier', 'a larger model tier', 'Local · Ollama', 'path: Cloud']) {
    expect(tierForAPath('x', line), line).toEqual([])
  }
})

// ---- the product's name (Phase 10 step 10-7, UI-09) ----------------------------------------------------------------

/**
 * The product's name is spelled in one file, `brand.ts`. This guard fails on "Finalysis" written anywhere else under
 * src/ or e2e/: a screen, a message, a test's expected text. Comments are left alone, and so is the lowercase
 * `finalysis` of keys and paths, which the rename doesn't touch.
 */
const FRONTEND = dirname(SRC)
const BRAND = join(SRC, 'brand.ts')
const NAME_IN_A_FILE = /Finalysis/

/**
 * The files that say the short name in a sentence. The full name is the default, so a new use of the short one is
 * added here on purpose. Tests are free to read either.
 */
const SAYS_THE_SHORT_NAME = [
  'components/chat/ChatTurnView.tsx',
  'components/corgi/CorgiSettings.tsx',
  'components/import/AfterBatch.tsx',
  'components/import/AfterImport.tsx',
  'components/import/AfterImportSettings.tsx',
  'components/mcp/McpSettings.tsx',
  'pages/GoalsPage.tsx',
  'shell/Brand.tsx',
  'vault/LoginScreen.tsx',
  'vault/PhoneAccessSettings.tsx',
  'vault/SetupScreen.tsx',
  'vault/UnlockScreen.tsx',
  'vault/VaultGate.tsx',
  'vault/VaultMessages.tsx',
  'vault/VaultSettings.tsx',
  'vault/vaultText.ts',
]

function isComment(line: string): boolean {
  return /^(\/\/|\/?\*|\{\/\*)/.test(line.trim())
}

/** The lines of `text` that spell the product's name outside a comment, as `name:line: text`. */
function spellsTheName(name: string, text: string): string[] {
  return text
    .split('\n')
    .flatMap((line, index) =>
      NAME_IN_A_FILE.test(line) && !isComment(line) ? [`${name}:${index + 1}: ${line.trim()}`] : [],
    )
}

test('no file under src/ or e2e/ spells the product’s name; they read it from brand.ts', () => {
  const files = [...sourceFiles(SRC), ...sourceFiles(join(FRONTEND, 'e2e'))].filter((file) => file !== BRAND)
  const found = files.flatMap((file) => spellsTheName(relative(FRONTEND, file), readFileSync(file, 'utf8')))
  expect(found).toEqual([])
})

test('the short name is said only in the listed files', () => {
  const says = sourceFiles(SRC)
    .filter((file) => file !== BRAND && !/\.test\.tsx?$/.test(file) && !file.startsWith(join(SRC, 'test')))
    .filter((file) => /\bSHORT_NAME\b/.test(readFileSync(file, 'utf8')))
    .map((file) => relative(SRC, file).split('\\').join('/'))
  expect(says.sort()).toEqual([...SAYS_THE_SHORT_NAME].sort())
})

test('the page’s title before the app loads is the full name', () => {
  const html = readFileSync(join(FRONTEND, 'index.html'), 'utf8')
  expect(html.match(/<title>(.*)<\/title>/)?.[1]).toBe(PRODUCT_NAME)
  expect(spellsTheName('index.html', html.replace(`<title>${PRODUCT_NAME}</title>`, ''))).toEqual([])
})

test('the full name is the short name and one more word', () => {
  expect(PRODUCT_NAME).toBe(`${SHORT_NAME} ${NAME_REST}`)
  expect(NAME_REST).toMatch(/^\S+$/)
})

test('the guard finds the name in a string, a template and JSX text, and leaves comments and lowercase alone', () => {
  for (const line of ["title: 'Finalysis is locked'", '<p>Connecting to Finalysis…</p>', '`${x} in Finalysis Ledger`']) {
    expect(spellsTheName('x', line), line).toHaveLength(1)
  }
  for (const line of ['// Finalysis keeps it', ' * the name Finalysis gives', '{/* Finalysis */}',
    "localStorage.getItem('finalysis.theme')", '<p>Connecting to {SHORT_NAME}…</p>']) {
    expect(spellsTheName('x', line), line).toEqual([])
  }
})
