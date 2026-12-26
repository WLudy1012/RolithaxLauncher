import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { stripTypeScriptTypes } from 'node:module'
import test from 'node:test'

async function loadModule(name, imports) {
  const file = new URL('../entry/src/main/ets/data/' + name + '.ets', import.meta.url)
  const source = (await readFile(file, 'utf8')).replace(/^import .*$/gm, '')
  const code = stripTypeScriptTypes(imports + '\n' + source)
  return import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))
}

const { ConsoleHistory, DaemonConsole } = await loadModule('DaemonConsole', '')
const { DaemonTransport } = await loadModule('DaemonTransport', `
const rcp = {
  createSession: () => ({}),
  Request: class {
    constructor(url, method, headers) { Object.assign(this, { url, method, headers }) }
  }
}
`)

test('console retains a bounded tail across bursts and clears all old slots', () => {
  const history = new ConsoleHistory()
  history.append('x'.repeat(4096))
  assert.equal(history.text().length, 2048)
  for (let line = 0; line < 50000; line++) history.append(String(line))
  const tail = history.text().split('\n')
  assert.equal(tail.length, 250)
  assert.equal(tail[0], '49750')
  assert.equal(tail.at(-1), '49999')
  history.clear()
  history.append('new')
  assert.equal(history.text(), 'new')
})

function session(polls, firstPoll) {
  return {
    requests: [],
    async request(path, method, body) {
      this.requests.push([path, method, body])
      if (path.includes('/negotiate')) return { status: 200, content: JSON.stringify({
        connectionId: 'local', availableTransports: [{ transport: 'LongPolling', transferFormats: ['Text'] }]
      }) }
      if (method === 'GET') {
        if (firstPoll) {
          const start = firstPoll
          firstPoll = null
          return start()
        }
        return polls.length ? { status: 200, content: polls.shift() } : { status: 204 }
      }
      return { status: 200 }
    },
    cancel() {},
    close() { this.closed = true }
  }
}

test('closing while the initial poll resolves never sends a late handshake', async () => {
  let hub
  const transport = session([], () => {
    hub.close()
    return { status: 200, content: '' }
  })
  hub = new DaemonConsole(transport)
  await hub.run(1, { connected: assert.fail, line: assert.fail, closed: assert.fail })
  assert.deepEqual(transport.requests.map(([, method]) => method), ['POST', 'GET', 'DELETE'])
})

test('fragmented console frames keep order without replaying commands', async () => {
  const sep = '\u001e'
  const line = JSON.stringify({ type: 1, target: 'ReceiveLog', arguments: ['就绪'] })
  const transport = session(['', '{}' + sep + line.slice(0, 5), line.slice(5) + sep + '{"type":7}' + sep])
  const hub = new DaemonConsole(transport)
  const events = []
  await hub.run(7, {
    connected: () => events.push('open'), line: value => events.push(value), closed: () => events.push('close')
  })
  assert.deepEqual(events, ['open', '就绪', 'close'])
  assert.equal(transport.requests.filter(([, , body]) => body?.includes('"JoinGroup"')).length, 1)
  assert.equal(transport.requests.filter(([, , body]) => body?.includes('"SendCommand"')).length, 0)
  await assert.rejects(hub.send('list'))
})

function downloadTransport(length, statusCode = 200) {
  const client = new DaemonTransport('https://example.invalid', '')
  client.session = {
    async fetch(request) {
      assert.equal(request.configuration.transfer.autoRedirect, false)
      request.destination(Uint8Array.of(1, 2).buffer)
      request.destination(Uint8Array.of(3).buffer)
      return { statusCode, headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': String(length) } }
    },
    cancel() { this.cancelled = true }
  }
  return client
}

test('download waits for pending writes and checks the response length', async () => {
  const output = []
  await downloadTransport(3).download('/file', async buffer => {
    if (buffer.byteLength === 2) await new Promise(resolve => setTimeout(resolve, 15))
    output.push(...new Uint8Array(buffer))
  })
  assert.deepEqual(output, [1, 2, 3])
  await assert.rejects(downloadTransport(4).download('/file', async () => {}))
  await assert.rejects(downloadTransport(3, 404).download('/file', async () => {}))
})

test('download cancels on write failure and skips queued chunks', async () => {
  const client = downloadTransport(3)
  let writes = 0
  await assert.rejects(client.download('/file', async () => {
    writes++
    throw new Error('disk full')
  }))
  assert.equal(writes, 1)
  assert.equal(client.session.cancelled, true)
})
