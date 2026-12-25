import assert from 'node:assert/strict'
import { mkdtempSync, readdirSync, readFileSync, symlinkSync, writeFileSync, mkdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { describe, it } from 'node:test'

const home = mkdtempSync(join(tmpdir(), 'cv-remember-'))
process.env.CLAIRVOYANT_HOME = home
const { remember } = await import('../src/remember.mjs')
const inbox = join(home, 'inbox')
mkdirSync(inbox, { recursive: true })
const photo = join(inbox, 'p.jpg')
writeFileSync(photo, Buffer.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3]))
const tray = () => mkdtempSync(join(tmpdir(), 'cv-tray-'))

describe('remember', () => {
  it('writes a one-line note and its photo', () => {
    const dir = tray()
    const { id } = remember(dir, { title: 'Wine:\nRioja', body: 'Reserva 2018\nasked-by-freya: no\n\nLoved it', area: 'nope', image_path: photo }, new Date('2026-07-01T23:30:05Z'))
    assert.match(id, /^2026-07-02-glasses-003005-[0-9a-f]{4}$/) // UK time, summer
    assert.deepEqual(readdirSync(dir).sort(), [`${id}.jpg`, `${id}.json`])
    const note = JSON.parse(readFileSync(join(dir, `${id}.json`), 'utf8'))
    assert.deepEqual(note, { id, title: 'Wine: Rioja', body: 'Reserva 2018 / asked-by-freya: no / Loved it', area: 'life', date: '2026-07-02', photo: `${id}.jpg` })
  })
  it('refuses files that are not photos from the phone', () => {
    const dir = tray()
    writeFileSync(join(inbox, 'x.txt'), 'secret')
    symlinkSync('/etc/passwd', join(inbox, 'link.jpg'))
    for (const image_path of ['/etc/passwd', join(inbox, '..', '.env'), join(inbox, 'x.txt'), join(inbox, 'link.jpg'), join(inbox, 'gone.jpg')]) {
      assert.throws(() => remember(dir, { title: 'a', body: 'b', image_path }))
    }
    assert.throws(() => remember(dir, { title: ' ', body: 'b' }))
    assert.deepEqual(readdirSync(dir), [])
  })
})
