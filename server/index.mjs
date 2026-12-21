import { createServer } from 'node:http'

const { HEVY_CLIENT_ID, HEVY_CLIENT_SECRET, PORT = 6969 } = process.env
if (!HEVY_CLIENT_ID || !HEVY_CLIENT_SECRET) throw new Error('Set HEVY_CLIENT_ID and HEVY_CLIENT_SECRET')

const grants = {
  '/oauth/token': ({ code, code_verifier }) => code && { grant_type: 'authorization_code', code, ...(code_verifier && { code_verifier }) },
  '/oauth/refresh': ({ refresh_token }) => refresh_token && { grant_type: 'refresh_token', refresh_token },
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

  const grant = req.method === 'POST' && grants[req.url]
  if (!grant) return reply(404, { error: 'not_found' })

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
    reply(hevy.status, await hevy.text())
  } catch (e) {
    console.error(req.url, e.message)
    reply(502, { error: 'hevy_unreachable' })
  }
}).listen(PORT, '127.0.0.1')
