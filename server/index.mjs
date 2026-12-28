import { readdirSync, readFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { extname } from 'node:path'

const { HEVY_CLIENT_ID, HEVY_CLIENT_SECRET, PORT = 6969 } = process.env
if (!HEVY_CLIENT_ID || !HEVY_CLIENT_SECRET) throw new Error('Set HEVY_CLIENT_ID and HEVY_CLIENT_SECRET')

const grants = {
  '/oauth/token': ({ code, code_verifier }) => code && { grant_type: 'authorization_code', code, ...(code_verifier && { code_verifier }) },
  '/oauth/refresh': ({ refresh_token }) => refresh_token && { grant_type: 'refresh_token', refresh_token },
}

const types = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css',
  '.js': 'text/javascript',
  '.svg': 'image/svg+xml',
  '.webp': 'image/webp',
  '.apk': 'application/vnd.android.package-archive',
}
const folder = new URL('./public/', import.meta.url)
const files = Object.fromEntries(readdirSync(folder).map(name => [
  name === 'index.html' ? '/' : `/${name}`,
  { type: types[extname(name)] ?? 'application/octet-stream', body: readFileSync(new URL(name, folder)) },
]))

const MAX_PER_MINUTE = 20
const hits = new Map()
setInterval(() => hits.clear(), 60_000)

function tooMany(req) {
  const ip = (req.headers['x-forwarded-for'] ?? '').split(',').at(-1).trim()
  const key = ip.split(':').slice(0, 4).join(':')
  hits.set(key, (hits.get(key) ?? 0) + 1)
  return hits.get(key) > MAX_PER_MINUTE
}

async function readJson(req) {
  let body = ''
  for await (const chunk of req) {
    body += chunk
    if (body.length > 10_000) throw new Error('Body too large')
  }
  return JSON.parse(body)
}

createServer(async (req, res) => {
  const reply = (status, body) => {
    res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' })
    res.end(typeof body === 'string' ? body : JSON.stringify(body))
  }

  const file = ['GET', 'HEAD'].includes(req.method) && files[req.url.split('?')[0]]
  if (file) {
    res.writeHead(200, { 'content-type': file.type, 'content-length': file.body.length, 'cache-control': 'no-cache' })
    return res.end(req.method === 'GET' ? file.body : undefined)
  }

  const grant = req.method === 'POST' && grants[req.url]
  if (!grant) return reply(404, { error: 'not_found' })
  if (tooMany(req)) return reply(503, { error: 'too_many_requests' })

  let params
  try {
    params = grant(await readJson(req))
  } catch {}
  if (!params) return reply(400, { error: 'invalid_request' })

  try {
    const hevy = await fetch('https://hevy.com/api/token', {
      method: 'POST',
      body: new URLSearchParams({ ...params, client_id: HEVY_CLIENT_ID, client_secret: HEVY_CLIENT_SECRET }),
      signal: AbortSignal.timeout(10_000),
    })
    reply(hevy.status === 429 ? 503 : hevy.status, await hevy.text())
  } catch (e) {
    console.error(req.url, e.message)
    reply(502, { error: 'hevy_unreachable' })
  }
}).listen(PORT, '127.0.0.1')
