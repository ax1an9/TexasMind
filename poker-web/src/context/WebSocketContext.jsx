import { createContext, useContext, useRef, useState, useCallback, useEffect } from 'react';
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client/dist/sockjs';

const WebSocketContext = createContext(null);
const WS_ENDPOINT = import.meta.env.VITE_WS_URL || '/ws/poker';
const AUTH_STORAGE_KEY = 'poker-auth';

function loadStoredAuth() {
  try {
    const raw = localStorage.getItem(AUTH_STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (parsed?.userId && parsed?.token) return parsed;
  } catch { /* ignore storage errors */ }
  return null;
}

function saveStoredAuth(auth) {
  try {
    if (auth) localStorage.setItem(AUTH_STORAGE_KEY, JSON.stringify(auth));
    else localStorage.removeItem(AUTH_STORAGE_KEY);
  } catch { /* ignore storage errors */ }
}

export function WebSocketProvider({ children }) {
  const clientRef = useRef(null);
  const [connected, setConnected] = useState(false);
  const [userId, setUserId] = useState(null);
  const [token, setToken] = useState(null);
  const [authError, setAuthError] = useState(null);
  const [connecting, setConnecting] = useState(false);
  // Map<number, { destination: string, callback: Function, stompSub: object | null }>
  const subscriptionsRef = useRef(new Map());
  const nextSubIdRef = useRef(1);

  const openStomp = useCallback((uid, authToken) => {
    if (clientRef.current?.active) return;

    const client = new Client({
      webSocketFactory: () => new SockJS(WS_ENDPOINT),
      connectHeaders: { token: authToken },
      onConnect: () => {
        setConnected(true);
        setConnecting(false);
        setUserId(uid);
        setToken(authToken);
        setAuthError(null);
        subscriptionsRef.current.forEach((entry) => {
          if (entry.stompSub) {
            try { entry.stompSub.unsubscribe(); } catch { /* ignore stale sub */ }
          }
          entry.stompSub = client.subscribe(entry.destination, entry.callback);
        });
      },
      onDisconnect: () => {
        setConnected(false);
      },
      onWebSocketClose: () => {
        setConnected(false);
      },
      onStompError: (frame) => {
        console.error('STOMP error:', frame.headers['message']);
        client.deactivate();
        if (clientRef.current === client) {
          clientRef.current = null;
        }
        setConnected(false);
        setConnecting(false);
        setAuthError(frame.headers['message'] || 'WebSocket authentication failed');
      },
    });

    client.activate();
    clientRef.current = client;
  }, []);

  const connect = useCallback(async (uid) => {
    if (clientRef.current?.active) return;
    setAuthError(null);
    setConnecting(true);
    try {
      const stored = loadStoredAuth();
      const headers = { 'Content-Type': 'application/json' };
      if (stored?.token && stored.userId === uid) {
        headers.Authorization = `Bearer ${stored.token}`;
      }
      const resp = await fetch('/api/auth/login', {
        method: 'POST',
        headers,
        body: JSON.stringify({ nickname: uid }),
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok || !data.token) {
        setConnecting(false);
        setAuthError(data.error || `Login failed (${resp.status})`);
        return;
      }
      saveStoredAuth({ userId: data.userId, token: data.token });
      openStomp(data.userId, data.token);
    } catch {
      setConnecting(false);
      setAuthError('Cannot reach authentication server');
    }
  }, [openStomp]);

  const disconnect = useCallback(() => {
    const activeToken = token || loadStoredAuth()?.token;
    if (activeToken) {
      fetch('/api/auth/logout', {
        method: 'POST',
        headers: { Authorization: `Bearer ${activeToken}` },
      }).catch(() => {});
    }
    saveStoredAuth(null);
    if (clientRef.current) {
      subscriptionsRef.current.forEach((entry) => {
        if (entry.stompSub) {
          try { entry.stompSub.unsubscribe(); } catch { /* ignore */ }
        }
      });
      subscriptionsRef.current.clear();
      clientRef.current.deactivate();
      clientRef.current = null;
    }
    setConnected(false);
    setConnecting(false);
    setUserId(null);
    setToken(null);
  }, [token]);

  // Auto-restore valid session on page refresh
  useEffect(() => {
    const stored = loadStoredAuth();
    if (!stored?.token) return;
    let cancelled = false;
    fetch('/api/auth/me', {
      headers: { Authorization: `Bearer ${stored.token}` },
    })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (cancelled) return;
        if (data?.userId) {
          openStomp(data.userId, stored.token);
        } else {
          saveStoredAuth(null);
        }
      })
      .catch(() => {});
    return () => { cancelled = true; };
  }, [openStomp]);

  const subscribe = useCallback((destination, callback) => {
    const id = nextSubIdRef.current++;
    const entry = { destination, callback, stompSub: null };
    subscriptionsRef.current.set(id, entry);

    if (clientRef.current?.connected) {
      entry.stompSub = clientRef.current.subscribe(destination, callback);
    }

    return () => {
      const existing = subscriptionsRef.current.get(id);
      if (existing?.stompSub) {
        try { existing.stompSub.unsubscribe(); } catch { /* ignore */ }
      }
      subscriptionsRef.current.delete(id);
    };
  }, []);

  const send = useCallback((destination, body, headers = {}) => {
    if (!clientRef.current?.connected) {
      console.warn('Cannot send, STOMP not connected');
      return false;
    }
    clientRef.current.publish({
      destination,
      body: JSON.stringify(body),
      headers: { 'content-type': 'application/json', ...headers },
    });
    return true;
  }, []);

  useEffect(() => {
    return () => {
      if (clientRef.current) {
        clientRef.current.deactivate();
      }
    };
  }, []);

  return (
    <WebSocketContext.Provider
      value={{ connected, connecting, userId, token, authError, connect, disconnect, subscribe, send }}
    >
      {children}
    </WebSocketContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function useWebSocket() {
  const ctx = useContext(WebSocketContext);
  if (!ctx) throw new Error('useWebSocket must be used within WebSocketProvider');
  return ctx;
}
