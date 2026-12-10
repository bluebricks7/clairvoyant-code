import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { describe, it } from 'node:test'
import { parseEnv } from '../src/config.mjs'
import { sniffImage } from '../src/hub.mjs'
import { candidateAddresses, isLoopbackAddress } from '../src/lib/net.mjs'
import { encodeQr, qrSvg } from '../src/lib/qrcode.mjs'
import { speakableText } from '../src/lib/tts.mjs'

const matrixHash = q => createHash('sha256').update(q.modules.map(r => r.map(c => (c ? 1 : 0)).join('')).join('\n')).digest('hex')

describe('QR encoder', () => {
  // These matrices were checked module-for-module against OpenCV's QR encoder.
  it('matches reference matrices', () => {
    assert.equal(matrixHash(encodeQr('hello world', { ecc: 'L', mask: 0 })), '03f942a0c3758b117ada4e1d2e5184c22dd5aec9b70693bf04351f96ddf1649f')
    assert.equal(matrixHash(encodeQr('hello world', { ecc: 'M', mask: 2 })), '851bd1031e2539fc5e015f26d9096341dd6514602a440a5806dd968b7c1c2355')
    const v15 = encodeQr('x'.repeat(200), { ecc: 'H', mask: 0 })
    assert.equal(v15.version, 15)
    assert.equal(matrixHash(v15), '076abd3b74e1c9b5dc80cf76d03d9db3922cebdcc17f5bcd19edbe8faaa91450')
  })

  it('fits a pairing link and renders SVG', () => {
    const uri = 'visionclaude://pair?h=192.168.1.123&p=18790&t=0123456789abcdef0123456789abcdef&n=DESKTOP-ABC123'
    const q = encodeQr(uri, { ecc: 'M' })
    assert.ok(q.version <= 7)
    assert.equal(q.size, q.version * 4 + 17)
    const svg = qrSvg(uri)
    assert.match(svg, /^<svg[^>]+viewBox="0 0 \d+ \d+"/)
  })

  it('refuses data that cannot fit', () => {
    assert.throws(() => encodeQr('x'.repeat(4000), { ecc: 'H' }), RangeError)
  })
})

describe('helpers', () => {
  it('parses .env files with CRLF line endings, quotes and comments', () => {
    const env = parseEnv('# comment\r\nA=1\r\nexport B="two words"\r\nC=3 # trailing\r\nD=\r\n')
    assert.deepEqual(env, { A: '1', B: 'two words', C: '3', D: '' })
  })

  it('makes markdown speakable', () => {
    assert.equal(speakableText('**Hi** see [docs](https://x.y) and `code`\n- item'), 'Hi see docs and code item')
    assert.equal(speakableText('```js\nconst a = 1\n```'), '(code omitted)')
  })

  it('recognises image types', () => {
    assert.equal(sniffImage(Buffer.from([0xff, 0xd8, 0xff, 0xe0]))?.ext, '.jpg')
    assert.equal(sniffImage(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0, 0, 0, 0]))?.ext, '.png')
    assert.equal(sniffImage(Buffer.from('not an image')), null)
  })

  it('handles loopback addresses', () => {
    assert.ok(isLoopbackAddress('127.0.0.1'))
    assert.ok(isLoopbackAddress('::ffff:127.0.0.1'))
    assert.ok(isLoopbackAddress('::1'))
    assert.ok(!isLoopbackAddress('192.168.1.5'))
  })

  it('lists candidate addresses without throwing', () => {
    const list = candidateAddresses()
    assert.ok(Array.isArray(list))
    for (const a of list) assert.match(a.address, /^\d+\.\d+\.\d+\.\d+$/)
  })
})
