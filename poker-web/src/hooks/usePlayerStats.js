import { useState, useEffect, useCallback } from 'react';
import { useWebSocket } from '../context/WebSocketContext';

export function usePlayerStats(playerId, statsWindow = 'allTime') {
  const { connected, subscribe, send } = useWebSocket();
  const [stats, setStats] = useState(null);
  const [style, setStyle] = useState(null);

  const fetchStats = useCallback(() => {
    if (!playerId || !connected) return;
    send('/app/player/stats', { playerId, window: statsWindow });
    send('/app/player/style', { playerId });
  }, [playerId, statsWindow, connected, send]);

  useEffect(() => {
    if (!playerId || !connected) return;

    const unsub1 = subscribe('/user/queue/player-stats', (msg) => {
      try {
        const data = JSON.parse(msg.body);
        if (data.playerId === playerId) setStats(data);
      } catch (e) {
        console.warn('Failed to parse player-stats message:', e);
      }
    });

    const unsub2 = subscribe('/user/queue/player-style', (msg) => {
      try {
        const data = JSON.parse(msg.body);
        if (data.playerId === playerId) setStyle(data);
      } catch (e) {
        console.warn('Failed to parse player-style message:', e);
      }
    });

    fetchStats();
    return () => { unsub1(); unsub2(); };
  }, [playerId, connected, subscribe, fetchStats]);

  return { stats, style, refresh: fetchStats };
}
