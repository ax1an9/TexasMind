import { createContext, useContext, useRef, useState, useCallback, useEffect } from 'react';
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client/dist/sockjs';

const WebSocketContext = createContext(null);
const WS_ENDPOINT = import.meta.env.VITE_WS_URL || '/ws/poker';
const AUTH_STORAGE_KEY = 'poker-auth';
const HEARTBEAT_MS = 5000;
const RECONNECT_DELAY_MS = 2000;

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
  const [connectionState, setConnectionState] = useState('DISCONNECTED');
  const [userId, setUserId] = useState(null);
  const [token, setToken] = useState(null);
  const [authError, setAuthError] = useState(null);
  const [activeRoom, setActiveRoom] = useState(null);
  const [reconnectCount, setReconnectCount] = useState(0);
  const [sessionReplaced, setSessionReplaced] = useState(false);
  const [sessionReplacedReason, setSessionReplacedReason] = useState(null);

  // Map<number, { destination: string, callback: Function, stompSub: object | null }>
  const subscriptionsRef = useRef(new Map());
  const nextSubIdRef = useRef(1);
  const hasConnectedOnceRef = useRef(false);
  const manualDisconnectRef = useRef(false);
  const sessionReplacedRef = useRef(false);
  const isOfflineRef = useRef(false);
  const userIdRef = useRef(null);

  const connected = connectionState === 'CONNECTED';
  const connecting = connectionState === 'CONNECTING';

  const clearActiveRoom = useCallback(() => {
    setActiveRoom(null);
  }, []);

  const openStomp = useCallback((uid, authToken) => {
    if (clientRef.current?.active) return;

    manualDisconnectRef.current = false;
    sessionReplacedRef.current = false;
    userIdRef.current = uid;
    setSessionReplaced(false);
    setSessionReplacedReason(null);
    setConnectionState(hasConnectedOnceRef.current ? 'RECONNECTING' : 'CONNECTING');

    const client = new Client({
      webSocketFactory: () => new SockJS(WS_ENDPOINT),
      connectHeaders: { token: authToken },
      heartbeatIncoming: HEARTBEAT_MS,
      heartbeatOutgoing: HEARTBEAT_MS,
      reconnectDelay: RECONNECT_DELAY_MS,
      onConnect: () => {
        hasConnectedOnceRef.current = true;
        isOfflineRef.current = false;

        // Subscribe to session-replaced notifications before user subscriptions
        client.subscribe('/user/queue/session-replaced', (msg) => {
          let reason = '';
          try {
            const parsed = JSON.parse(msg.body);
            reason = parsed?.reason || '';
          } catch { /* ignore malformed payload */ }
          sessionReplacedRef.current = true;
          setSessionReplaced(true);
          setSessionReplacedReason(reason);
          setConnectionState('DISCONNECTED');
          if (clientRef.current === client) {
            clientRef.current = null;
          }
          client.deactivate();
        });

        // Re-attach ALL active subscriptions BEFORE incrementing reconnectCount
        subscriptionsRef.current.forEach((entry) => {
          if (entry.stompSub) {
            try { entry.stompSub.unsubscribe(); } catch { /* ignore stale sub */ }
          }
          entry.stompSub = client.subscribe(entry.destination, entry.callback);
        });

        setConnectionState('CONNECTED');
        setUserId(uid);
        setToken(authToken);
        setAuthError(null);
        setReconnectCount((c) => c + 1);
      },
      onDisconnect: () => {
        if (manualDisconnectRef.current || sessionReplacedRef.current) {
          setConnectionState('DISCONNECTED');
        } else if (hasConnectedOnceRef.current || userIdRef.current) {
          setConnectionState('RECONNECTING');
        } else {
          setConnectionState('DISCONNECTED');
        }
      },
      onWebSocketClose: () => {
        if (manualDisconnectRef.current || sessionReplacedRef.current) {
          setConnectionState('DISCONNECTED');
        } else if (hasConnectedOnceRef.current || userIdRef.current) {
          setConnectionState('RECONNECTING');
        } else {
          setConnectionState('DISCONNECTED');
        }
      },
      onStompError: (frame) => {
        console.error('STOMP error:', frame.headers['message']);
        client.deactivate();
        if (clientRef.current === client) {
          clientRef.current = null;
        }
        setConnectionState('DISCONNECTED');
        setAuthError(frame.headers['message'] || 'WebSocket authentication failed');
        if (!hasConnectedOnceRef.current) {
          userIdRef.current = null;
          setUserId(null);
          setToken(null);
          saveStoredAuth(null);
        }
      },
    });

    client.activate();
    clientRef.current = client;
  }, []);

  const connect = useCallback(async (uid) => {
    if (clientRef.current?.active) return;
    setAuthError(null);
    setSessionReplaced(false);
    setSessionReplacedReason(null);
    hasConnectedOnceRef.current = false;
    setConnectionState('CONNECTING');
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
        setConnectionState('DISCONNECTED');
        setAuthError(data.error || `Login failed (${resp.status})`);
        return;
      }
      saveStoredAuth({ userId: data.userId, token: data.token });
      setUserId(data.userId);
      setToken(data.token);
      openStomp(data.userId, data.token);
    } catch {
      setConnectionState('DISCONNECTED');
      setAuthError('Cannot reach authentication server');
    }
  }, [openStomp]);

  const disconnect = useCallback(() => {
    manualDisconnectRef.current = true;
    hasConnectedOnceRef.current = false;
    userIdRef.current = null;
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
    setConnectionState('DISCONNECTED');
    setUserId(null);
    setToken(null);
    setActiveRoom(null);
    setSessionReplaced(false);
    setSessionReplacedReason(null);
  }, [token]);

  const resetAfterSessionReplaced = useCallback(() => {
    manualDisconnectRef.current = true;
    hasConnectedOnceRef.current = false;
    sessionReplacedRef.current = false;
    userIdRef.current = null;
    // Do NOT call /api/auth/logout here because the new tab is actively using the same token!
    if (clientRef.current) {
      clientRef.current.deactivate();
      clientRef.current = null;
    }
    subscriptionsRef.current.clear();
    setConnectionState('DISCONNECTED');
    setUserId(null);
    setToken(null);
    setActiveRoom(null);
    setSessionReplaced(false);
    setSessionReplacedReason(null);
  }, []);

  // Auto-restore valid session (and active room if seated) on page refresh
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
          userIdRef.current = data.userId;
          setUserId(data.userId);
          setToken(stored.token);
          if (data.activeRoomId) {
            setActiveRoom({
              roomId: data.activeRoomId,
              roomName: data.activeRoomName || data.activeRoomId,
            });
          }
          openStomp(data.userId, stored.token);
        } else {
          saveStoredAuth(null);
        }
      })
      .catch(() => {});
    return () => { cancelled = true; };
  }, [openStomp]);

  // Browser offline / online listeners for instant banner and accelerated reconnect
  useEffect(() => {
    const handleOffline = () => {
      if (clientRef.current?.active && !sessionReplacedRef.current && !manualDisconnectRef.current) {
        isOfflineRef.current = true;
        setConnectionState('RECONNECTING');
      }
    };
    const handleOnline = () => {
      if (isOfflineRef.current && !sessionReplacedRef.current && !manualDisconnectRef.current) {
        isOfflineRef.current = false;
        if (clientRef.current?.active) {
          try {
            clientRef.current.forceDisconnect();
          } catch { /* ignore */ }
        }
      }
    };
    window.addEventListener('offline', handleOffline);
    window.addEventListener('online', handleOnline);
    return () => {
      window.removeEventListener('offline', handleOffline);
      window.removeEventListener('online', handleOnline);
    };
  }, []);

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
      value={{
        connected,
        connecting,
        connectionState,
        userId,
        token,
        authError,
        activeRoom,
        clearActiveRoom,
        reconnectCount,
        sessionReplaced,
        sessionReplacedReason,
        resetAfterSessionReplaced,
        connect,
        disconnect,
        subscribe,
        send,
      }}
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
