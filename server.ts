import http from 'http';
import path from 'path';
import express from 'express';
import { WebSocketServer } from 'ws';
import { GameManager } from './game-backend/GameManager';

const PORT = Number(process.env.PORT || 3000);

async function bootstrap() {
  const app = express();
  app.use(express.json({ limit: '64kb' }));

  const gameManager = new GameManager();

  // REST API endpoints (all in-memory, no database or user accounts)
  app.get('/api/health', (_req, res) => {
    res.json({ status: 'ok' });
  });

  app.post('/api/session', (req, res) => {
    const created = gameManager.createSession(req.body?.nickname);
    if (!created) {
      res.status(400).json({ error: 'Nickname must be between 2 and 20 characters.' });
      return;
    }
    res.json(created);
  });

  app.get('/api/rooms', (_req, res) => {
    res.json({ rooms: gameManager.listPublicRooms() });
  });

  const server = http.createServer(app);

  // WebSocket server mounted on the same HTTP server and port
  const wss = new WebSocketServer({ server, path: '/ws' });
  wss.on('connection', (ws) => {
    ws.on('message', (data) => {
      gameManager.handleMessage(ws, data.toString());
    });
    ws.on('close', () => {
      gameManager.handleSocketClose(ws);
    });
    ws.on('error', () => {
      gameManager.handleSocketClose(ws);
    });
  });

  if (process.env.NODE_ENV !== 'production') {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.resolve(process.cwd(), 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  }

  server.listen(PORT, '0.0.0.0', () => {
    console.log(`Craterfall server running on http://0.0.0.0:${PORT}`);
  });
}

bootstrap().catch((err) => {
  console.error('Failed to start Craterfall server:', err);
  process.exit(1);
});
