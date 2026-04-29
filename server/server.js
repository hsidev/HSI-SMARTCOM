/**
 * Minimal LAN signaling server for the intercom test app.
 * Relays WebRTC SDP offers/answers and ICE candidates between named clients.
 *
 * Message types relayed: offer, answer, ice-candidate, bye, reject
 * Bookkeeping: register, registered, users (broadcast), error
 */

const WebSocket = require('ws');
const { Bonjour } = require('bonjour-service');

const PORT = process.env.PORT || 8080;
const SERVICE_NAME = process.env.SERVICE_NAME || 'Intercom Hub';

const wss = new WebSocket.Server({ port: PORT, host: '0.0.0.0' });
const clients = new Map(); // username -> WebSocket

console.log(`Signaling server listening on 0.0.0.0:${PORT}`);

// Advertise ourselves on the LAN as `_intercom._tcp` so the Android app can
// auto-discover us via NsdManager. No more typing IP addresses.
const bonjour = new Bonjour();
const advertised = bonjour.publish({
  name: SERVICE_NAME,
  type: 'intercom',
  port: Number(PORT),
  protocol: 'tcp',
});
advertised.on('up', () => console.log(`mDNS: advertising "${SERVICE_NAME}" as _intercom._tcp on port ${PORT}`));
advertised.on('error', (err) => console.warn('mDNS error:', err.message));

function shutdown() {
  console.log('\nShutting down...');
  try { advertised.stop(() => bonjour.destroy()); } catch (_) {}
  try { wss.close(); } catch (_) {}
  setTimeout(() => process.exit(0), 300);
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

wss.on('connection', (ws, req) => {
  let username = null;
  console.log('New connection from', req.socket.remoteAddress);

  ws.on('message', (data) => {
    let msg;
    try {
      msg = JSON.parse(data.toString());
    } catch (e) {
      console.error('Invalid JSON received');
      return;
    }

    console.log(`<- ${msg.type} from ${username || '?'}`);

    switch (msg.type) {
      case 'register': {
        const requested = String(msg.username || '').trim();
        if (!requested) {
          ws.send(JSON.stringify({ type: 'error', message: 'Empty username' }));
          return;
        }
        if (clients.has(requested)) {
          ws.send(JSON.stringify({ type: 'error', message: 'Username already taken' }));
          return;
        }
        username = requested;
        clients.set(username, ws);
        ws.send(JSON.stringify({ type: 'registered', username }));
        broadcastUsers();
        break;
      }
      case 'offer':
      case 'answer':
      case 'ice-candidate':
      case 'bye':
      case 'reject':
      case 'broadcast-offer':
      case 'broadcast-answer':
      case 'broadcast-ice':
      case 'broadcast-end': {
        if (!msg.to || !username) return;
        const target = clients.get(msg.to);
        if (target && target.readyState === WebSocket.OPEN) {
          msg.from = username;
          target.send(JSON.stringify(msg));
          console.log(`-> ${msg.type} ${username} -> ${msg.to}`);
        } else {
          console.log(`Target ${msg.to} not online`);
        }
        break;
      }
      default:
        console.log('Unknown message type:', msg.type);
    }
  });

  ws.on('close', () => {
    if (username) {
      clients.delete(username);
      console.log(`${username} disconnected`);
      broadcastUsers();
    }
  });

  ws.on('error', (err) => {
    console.error('WS error:', err.message);
  });
});

function broadcastUsers() {
  const users = [...clients.keys()];
  const payload = JSON.stringify({ type: 'users', users });
  clients.forEach((ws) => {
    if (ws.readyState === WebSocket.OPEN) ws.send(payload);
  });
}
