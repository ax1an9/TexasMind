import { createContext, useContext, useRef, useState, useCallback, useEffect } from 'react';
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client/dist/sockjs';

const WebSocketContext = createContext(null);
const WS_ENDPOINT = import.meta.env.VITE_WS_URL || '/ws/poker';

export function WebSocketProvider({ children }) {
  const clientRef = useRef(null);
  const [connected, setConnected] = useState(false);
  const [userId, setUserId] = useState(null);
  // Map<number, { destination: string, callback: Function, stompSub: object | null }>
  const subscriptionsRef = useRef(new Map());
  const nextSubIdRef = useRef(1);

  const connect = useCallback((uid) => {
    if (clientRef.current?.active) return;

    const client = new Client({
      webSocketFactory: () => new SockJS(WS_ENDPOINT),
      connectHeaders: { userId: uid },
      onConnect: () => {
        setConnected(true);
        setUserId(uid);
        // Re-subscribe all registered listeners cleanly without mutating Map keys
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
      },
    });

    client.activate();
    clientRef.current = client;
  }, []);

  const disconnect = useCallback(() => {
    if (clientRef.current) {
      subscriptionsRef.current.forEach((entry) => {
        if (entry.stompSub) {
          try { entry.stompSub.unsubscribe(); } catch { /* ignore */ }
        }
      });
      subscriptionsRef.current.clear();
      clientRef.current.deactivate();
      clientRef.current = null;
      setConnected(false);
      setUserId(null);
    }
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
    <WebSocketContext.Provider value={{ connected, userId, connect, disconnect, subscribe, send }}>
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
