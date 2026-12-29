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
  const {
    connecting,
    connectionState,
    userId,
    activeRoom,
    clearActiveRoom,
    sessionReplaced,
    resetAfterSessionReplaced,
    authError,
    connect,
    send,
  } = useWebSocket();
  const [inputId, setInputId] = useState('');
  const [currentRoom, setCurrentRoom] = useState(null);
  const [initialRoomState, setInitialRoomState] = useState(null);
  const [viewingProfile, setViewingProfile] = useState(null);
  const [viewingReplays, setViewingReplays] = useState(false);
  const [lobbyNotice, setLobbyNotice] = useState(null);

  const effectiveRoom = currentRoom || activeRoom;

  const handleJoinRoom = useCallback((roomId, roomName, roomState) => {
    setLobbyNotice(null);
    setCurrentRoom({ roomId, roomName });
    setInitialRoomState(roomState || null);
  }, []);

  const handleOpenProfile = useCallback((pid) => {
    setViewingProfile(pid);
  }, []);

  const handleOpenReplays = useCallback(() => {
    setViewingReplays(true);
  }, []);

  const handleResumeFailed = useCallback((reason) => {
    setCurrentRoom(null);
    setInitialRoomState(null);
    clearActiveRoom();
    const notice = reason === 'GRACE_EXPIRED_OR_CLOSED'
      ? t('common:resumeExpiredNotice')
      : t('common:resumeClosedNotice');
    setLobbyNotice(notice);
  }, [clearActiveRoom, t]);

  if (sessionReplaced) {
    return (
      <div className={styles.login}>
        <div className={styles.loginCard}>
          <h1 className={styles.loginTitle}>{t('common:sessionReplacedTitle')}</h1>
          <p className={styles.loginSub}>{t('common:sessionReplacedDesc')}</p>
          <button
            type="button"
            className={styles.loginBtn}
            onClick={() => {
              setCurrentRoom(null);
              setInitialRoomState(null);
              resetAfterSessionReplaced();
            }}
          >
            {t('common:backToLogin')}
          </button>
          <div className={styles.langRow}><LanguageSwitcher /></div>
        </div>
      </div>
    );
  }

  if (!userId) {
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

  const showReconnectBanner = connectionState === 'RECONNECTING' || connectionState === 'CONNECTING';
  const bannerText = connectionState === 'RECONNECTING'
    ? t('common:reconnectingBanner')
    : t('common:connectingBanner');

  let content;
  if (viewingProfile) {
    content = <Profile playerId={viewingProfile} onBack={() => setViewingProfile(null)} />;
  } else if (viewingReplays) {
    content = <Replay onBack={() => setViewingReplays(false)} />;
  } else if (effectiveRoom) {
    content = (
      <Game
        roomId={effectiveRoom.roomId}
        roomName={effectiveRoom.roomName}
        initialRoomState={initialRoomState}
        onResumeFailed={handleResumeFailed}
        onLeave={() => {
          send('/app/room/leave', { roomId: effectiveRoom.roomId });
          setCurrentRoom(null);
          setInitialRoomState(null);
          clearActiveRoom();
        }}
      />
    );
  } else {
    content = (
      <Lobby
        notice={lobbyNotice}
        onDismissNotice={() => setLobbyNotice(null)}
        onJoinRoom={handleJoinRoom}
        onOpenProfile={handleOpenProfile}
        onOpenReplays={handleOpenReplays}
      />
    );
  }

  return (
    <>
      {showReconnectBanner && (
        <div className={styles.reconnectBanner} role="status" aria-live="polite">
          <span className={styles.reconnectDot} />
          <span>{bannerText}</span>
        </div>
      )}
      {content}
    </>
  );
}
