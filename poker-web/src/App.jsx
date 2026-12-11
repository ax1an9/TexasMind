import { useState, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { useWebSocket } from './context/WebSocketContext';
import Lobby from './pages/Lobby';
import Game from './pages/Game';
import Profile from './pages/Profile';
import Replay from './pages/Replay';
import LanguageSwitcher from './components/LanguageSwitcher';
import styles from './App.module.css';

export default function App() {
  const { t } = useTranslation(['common']);
  const { connected, connecting, authError, connect, send } = useWebSocket();
  const [inputId, setInputId] = useState('');
  const [currentRoom, setCurrentRoom] = useState(null);
  const [initialRoomState, setInitialRoomState] = useState(null);
  const [viewingProfile, setViewingProfile] = useState(null);
  const [viewingReplays, setViewingReplays] = useState(false);

  const handleJoinRoom = useCallback((roomId, roomName, roomState) => {
    setCurrentRoom({ roomId, roomName });
    setInitialRoomState(roomState || null);
  }, []);

  const handleOpenProfile = useCallback((pid) => {
    setViewingProfile(pid);
  }, []);

  const handleOpenReplays = useCallback(() => {
    setViewingReplays(true);
  }, []);

  if (!connected) {
    return (
      <div className={styles.login}>
        <div className={styles.loginCard}>
          <h1 className={styles.loginTitle}>Texas Hold'em</h1>
          <p className={styles.loginSub}>{t('common:loginSubtitle')}</p>
          <form onSubmit={(e) => { e.preventDefault(); if (inputId.trim()) connect(inputId.trim()); }}>
            <input
              className={styles.loginInput}
              value={inputId}
              onChange={e => setInputId(e.target.value)}
              placeholder={t('common:nicknamePlaceholder')}
              disabled={connecting}
              autoFocus
            />
            <button type="submit" className={styles.loginBtn} disabled={connecting}>
              {connecting ? t('common:thinking') : t('common:connect')}
            </button>
          </form>
          {authError && (
            <p role="alert" style={{ color: '#f87171', marginTop: 12, fontSize: 13 }}>{authError}</p>
          )}
          <div className={styles.langRow}><LanguageSwitcher /></div>
        </div>
      </div>
    );
  }

  if (viewingProfile) {
    return <Profile playerId={viewingProfile} onBack={() => setViewingProfile(null)} />;
  }

  if (viewingReplays) {
    return <Replay onBack={() => setViewingReplays(false)} />;
  }

  if (currentRoom) {
    return (
      <Game
        roomId={currentRoom.roomId}
        roomName={currentRoom.roomName}
        initialRoomState={initialRoomState}
        onLeave={() => {
          send('/app/room/leave', { roomId: currentRoom.roomId });
          setCurrentRoom(null);
          setInitialRoomState(null);
        }}
      />
    );
  }

  return (
    <Lobby
      onJoinRoom={handleJoinRoom}
      onOpenProfile={handleOpenProfile}
      onOpenReplays={handleOpenReplays}
    />
  );
}
