import { useState, useEffect, useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useWebSocket } from '../context/WebSocketContext';
import Board from '../components/Board';
import Card from '../components/Card';
import Player from '../components/Player';
import PlayerHUD from '../components/PlayerHUD';
import ActionBar from '../components/ActionBar';
import HintPanel from '../components/HintPanel';
import { getAgentLabel } from '../utils/agentLabels';
import LanguageSwitcher from '../components/LanguageSwitcher';
import styles from './Game.module.css';

export default function Game({ roomId, roomName, initialRoomState, onLeave, onResumeFailed }) {
  const { t } = useTranslation(['game', 'common']);
  const { connected, reconnectCount, send, subscribe, userId } = useWebSocket();
  const [gameState, setGameState] = useState(null);
  const [gameResult, setGameResult] = useState(null);
  const [sessionSummary, setSessionSummary] = useState(null);
  const [roomState, setRoomState] = useState(initialRoomState || null);
  const [hint, setHint] = useState(null);
  const [isMyTurn, setIsMyTurn] = useState(false);
  const [actionRequired, setActionRequired] = useState(null);
  const [actionError, setActionError] = useState(null);
  const [lastPotAmount, setLastPotAmount] = useState(0);
  const [selectedBotType, setSelectedBotType] = useState('monte_carlo');
  const [topicAuth, setTopicAuth] = useState({ roomId: null, epoch: 0 });
  const prevPhaseRef = useRef(null);
  const prevHandRef = useRef(null);
  const prevBetRef = useRef(null);
  const lastAutoHintKeyRef = useRef(null);
  const reconnectCountRef = useRef(reconnectCount);
  const onResumeFailedRef = useRef(onResumeFailed);

  useEffect(() => {
    reconnectCountRef.current = reconnectCount;
  }, [reconnectCount]);

  useEffect(() => {
    onResumeFailedRef.current = onResumeFailed;
  }, [onResumeFailed]);

  // Persistent user-queue subscriptions stay registered across temporary disconnects;
  // WebSocketContext re-attaches them onConnect BEFORE incrementing reconnectCount.
  useEffect(() => {
    const safeParse = (body) => {
      try { return JSON.parse(body); } catch { return null; }
    };

    const unsub1 = subscribe('/user/queue/game-state', (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.gameId && !data.gameId.startsWith(roomId + '_')) return;
      setGameState(data);
      setActionError(null);
      // Do not clear gameResult if this is the SETTLED state update arriving around GAME_RESULT
      if (data.phase !== 'SETTLED') {
        setGameResult(null);
        setSessionSummary(null);
      } else {
        setHint(null);
      }
      const handKey = data.gameId || data.handNumber || null;
      const handChanged = prevHandRef.current !== null && prevHandRef.current !== handKey;
      const phaseChanged = prevPhaseRef.current !== null && prevPhaseRef.current !== data.phase;
      const betChanged = prevBetRef.current !== null && prevBetRef.current !== data.currentBet;
      if (handChanged) {
        setHint(null);
        setActionRequired(null);
        lastAutoHintKeyRef.current = null;
      } else if (phaseChanged || betChanged) {
        setHint(null);
      }
      prevHandRef.current = handKey;
      prevPhaseRef.current = data.phase;
      prevBetRef.current = data.currentBet;

      const myTurn = data.currentPlayerId === userId;
      setIsMyTurn(myTurn);
      if (!myTurn) {
        setActionRequired(null);
      }

      if (data.pot?.totalPot > 0) {
        setLastPotAmount(data.pot.totalPot);
      }

      const selfPlayer = (data.players || []).find(p => p.seatId === userId);
      if (
        myTurn &&
        (data.phase === 'FLOP' || data.phase === 'TURN' || data.phase === 'RIVER') &&
        selfPlayer && !selfPlayer.folded && !selfPlayer.allIn
      ) {
        const autoHintKey = `${handKey}|${data.phase}|${data.currentBet}|${data.pot?.totalPot || 0}`;
        if (lastAutoHintKeyRef.current !== autoHintKey) {
          lastAutoHintKeyRef.current = autoHintKey;
          send('/app/game/hint', { roomId });
        }
      }
    });

    const unsub2 = subscribe('/user/queue/action-required', (msg) => {
      const data = safeParse(msg.body);
      if (data?.gameId && !data.gameId.startsWith(roomId + '_')) return;
      setActionRequired({ ...data, receivedAt: Date.now() });
      setActionError(null);
      setIsMyTurn(true);
    });

    const unsub3 = subscribe('/user/queue/hint-result', (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.gameId && data.gameId !== roomId) return;
      setHint(data);
    });

    const unsub4 = subscribe('/user/queue/room-state', (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.roomId && data.roomId !== roomId) return;
      setRoomState(data);
    });

    const unsub5 = subscribe('/user/queue/game-result', (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.gameId && !data.gameId.startsWith(roomId + '_')) return;
      setGameResult(data);
    });

    const unsub6 = subscribe('/user/queue/session-summary', (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.roomId && data.roomId !== roomId) return;
      setSessionSummary(data);
    });

    const unsub7 = subscribe('/user/queue/room-resume', (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.resumed) {
        setActionError(null);
        setTopicAuth({ roomId, epoch: reconnectCountRef.current || 1 });
      } else {
        onResumeFailedRef.current?.(data.reason || 'GRACE_EXPIRED_OR_CLOSED');
      }
    });

    const unsub8 = subscribe('/user/queue/error', (msg) => {
      const data = safeParse(msg.body);
      if (!data?.message) return;
      setActionError(data.message);
      if (data.errorCode === 'INVALID_ACTION' || data.code === 'INVALID_ACTION') {
        setIsMyTurn(true);
      }
    });

    return () => {
      unsub1(); unsub2(); unsub3(); unsub4(); unsub5(); unsub6(); unsub7(); unsub8();
    };
  }, [roomId, subscribe, userId, send]);

  // Subscribe to /topic/room/{roomId} ONLY after ROOM_RESUME(true) confirms active membership
  // for the current connection epoch, preventing unauthorized-subscribe STOMP errors on expired grace.
  useEffect(() => {
    if (!connected || topicAuth.roomId !== roomId || topicAuth.epoch === 0 || topicAuth.epoch !== reconnectCount) {
      return undefined;
    }

    const safeParse = (body) => {
      try { return JSON.parse(body); } catch { return null; }
    };

    const unsubTopic = subscribe('/topic/room/' + roomId, (msg) => {
      const data = safeParse(msg.body);
      if (!data) return;
      if (data.type === 'GAME_RESULT') {
        setGameResult(data);
      } else if (data.type === 'SESSION_SUMMARY') {
        setSessionSummary(data);
      } else if (data.type === 'ROOM_STATE') {
        setRoomState(data);
      }
    });

    return () => { unsubTopic(); };
  }, [connected, reconnectCount, topicAuth, roomId, subscribe]);

  // Request authoritative resume snapshot on mount and after every STOMP reconnection
  useEffect(() => {
    if (!connected) return;
    send('/app/room/resume', {});
  }, [connected, reconnectCount, roomId, send]);

  const handleAction = useCallback((actionType, amount) => {
    setActionError(null);
    const ok = send('/app/game/action', { roomId, action: actionType, amount });
    if (ok) {
      setIsMyTurn(false);
      setHint(null);
    }
  }, [send, roomId]);

  const handleStartGame = () => {
    send('/app/room/start', { roomId });
    setGameResult(null);
    setSessionSummary(null);
    setLastPotAmount(0);
    setHint(null);
    prevPhaseRef.current = null;
    prevHandRef.current = null;
    prevBetRef.current = null;
    lastAutoHintKeyRef.current = null;
  };

  const handleReady = () => {
    const isReady = roomState?.players?.find(p => p.seatId === userId)?.ready;
    send(isReady ? '/app/room/unready' : '/app/room/ready', { roomId });
  };

  const handleAddBot = (agentType) => {
    send('/app/room/add-bot', { roomId, agentType });
  };

  const handleRemoveBot = (botId) => {
    send('/app/room/remove-bot', { roomId, botId });
  };

  const handleRequestHint = () => {
    send('/app/game/hint', { roomId });
  };

  const players = gameState?.players || [];
  const self = players.find(p => p.seatId === userId);
  const opponents = players.filter(p => p.seatId !== userId);
  const isSettled = gameState?.phase === 'SETTLED';
  const inGame = gameState && gameState.phase !== 'WAITING';
  const isSpectating = Boolean(inGame && !self);
  const isHost = roomState?.hostId === userId;
  const mySlot = roomState?.players?.find(p => p.seatId === userId);
  const myReady = mySlot?.ready;
  const isEliminatedSpectator = Boolean(inGame && !self && mySlot?.eliminated);
  const isReconnectedSpectator = Boolean(inGame && !self && !mySlot?.eliminated);
  const canStart = roomState?.canStart && isHost;
  const roomModeLabel = roomState?.gameMode === 'CLASSIC'
    ? t('game:modeClassic')
    : t('game:modeTournament');

  const formatRank = (rank) => {
    if (rank === 1) return '🥇 #1';
    if (rank === 2) return '🥈 #2';
    if (rank === 3) return '🥉 #3';
    if (rank > 3) return `#${rank}`;
    return '—';
  };

  const sortedSummaryPlayers = [...(sessionSummary?.players || [])].sort((a, b) => {
    const rankA = a.rank > 0 ? a.rank : Number.MAX_SAFE_INTEGER;
    const rankB = b.rank > 0 ? b.rank : Number.MAX_SAFE_INTEGER;
    if (rankA !== rankB) return rankA - rankB;
    return b.finalChips - a.finalChips;
  });

  const displayPot = (gameState?.pot?.totalPot > 0) ? gameState.pot.totalPot : lastPotAmount;

  const formatDuration = (ms) => {
    const secs = Math.floor(ms / 1000);
    const mins = Math.floor(secs / 60);
    const remainSecs = secs % 60;
    return mins > 0
      ? t('game:durationFormat', { min: mins, sec: remainSecs })
      : t('game:durationSec', { sec: remainSecs });
  };

  const showWaitingRoom = (!inGame || Boolean(sessionSummary)) && Boolean(roomState);

  return (
    <div className={styles.game}>
      <header className={styles.header}>
        <div className={styles.headerLeft}>
          <span className={styles.brand}><span>♠</span> TexasMind</span>
          <span className={styles.roomPill}>{roomState?.roomName || roomName || roomId}</span>
          {roomState?.gameMode && <span className={styles.modePill}>{roomModeLabel}</span>}
          {inGame && !sessionSummary && <span className={styles.phase}>{gameState?.phase}</span>}
        </div>
        <div className={styles.headerRight}>
          <LanguageSwitcher />
          <button className={styles.leaveBtn} onClick={onLeave}>{t('game:leaveRoom')}</button>
        </div>
      </header>

      {showWaitingRoom ? (
        <div className={styles.waitingRoom}>
          {sessionSummary && (
            <div className={styles.inlineSummary}>
              <h3 className={styles.inlineSummaryTitle}>{t('game:lastSummary')}</h3>
              <div className={styles.inlineSummaryMeta}>
                <span>{t('game:totalHands')}: {sessionSummary.totalHands}</span>
                <span>{t('game:duration')}: {formatDuration(sessionSummary.durationMs)}</span>
              </div>
              <div className={styles.inlineSummaryTable}>
                <div className={styles.inlineSummaryHeader}>
                  <span>{t('game:rankHeader')}</span>
                  <span>{t('game:playerHeader')}</span>
                  <span>{t('game:startingChips')}</span>
                  <span>{t('game:finalChips')}</span>
                  <span>{t('game:netProfit')}</span>
                </div>
                {sortedSummaryPlayers.map(p => (
                  <div key={p.seatId} className={`${styles.inlineSummaryRow} ${p.busted ? styles.bustedRow : ''}`}>
                    <span className={styles.summaryRank}>{formatRank(p.rank)}</span>
                    <span className={styles.summaryName}>
                      {p.seatId}{p.seatId === userId && t('game:youSuffix')}
                      {p.busted && ' 💀'}
                      {p.departed && (
                        <span className={styles.departedBadge}>{t('game:departedBadge')}</span>
                      )}
                    </span>
                    <span>{p.startingChips}</span>
                    <span>{p.finalChips}</span>
                    <span className={p.netChange >= 0 ? styles.positive : styles.negative}>
                      {p.netChange >= 0 ? '+' : ''}{p.netChange}
                    </span>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div className={styles.playerList}>
            <h3 className={styles.playerListTitle}>
              {t('game:playerCount', { current: roomState.players.length, max: roomState.maxPlayers })}
            </h3>
            {roomState.players.map(p => {
              const isDisconnected = p.connected === false;
              return (
                <div
                  key={p.seatId}
                  className={`${styles.playerSlot} ${p.eliminated ? styles.eliminatedSlot : ''} ${isDisconnected ? styles.playerSlotDisconnected : ''}`}
                >
                  <span className={styles.slotName}>
                    {p.seatId}
                    {p.host && <span className={styles.hostBadge}>{t('common:host')}</span>}
                    {p.ai && (
                      <span className={`${styles.aiBadge} ${styles[`aiBadge_${p.agentType || 'simple'}`] || styles.aiBadgeSimple}`}>
                        {getAgentLabel(p.agentType || 'simple')}
                      </span>
                    )}
                    {p.eliminated && (
                      <span className={styles.eliminatedBadge}>{t('game:eliminated')}</span>
                    )}
                    {isDisconnected && (
                      <span className={styles.reconnectingBadge}>{t('game:reconnectingBadge')}</span>
                    )}
                    {p.seatId === userId && t('game:youSuffix')}
                  </span>
                  <span className={styles.slotMeta}>
                    {typeof p.chips === 'number' && (
                      <span className={styles.slotChips}>${p.chips}</span>
                    )}
                    {isDisconnected ? (
                      <span className={`${styles.readyStatus} ${styles.notReady}`}>
                        {t('game:reconnectingBadge')}
                      </span>
                    ) : (p.eliminated && !sessionSummary) ? (
                      <span className={styles.eliminatedStatus}>{t('game:eliminated')}</span>
                    ) : (
                      <span className={`${styles.readyStatus} ${p.ready ? styles.ready : styles.notReady}`}>
                        {p.ready ? t('common:ready') : t('common:notReady')}
                      </span>
                    )}
                    {isHost && p.ai && (
                      <button className={styles.removeBotBtn} onClick={() => handleRemoveBot(p.seatId)}>
                        {t('common:remove')}
                      </button>
                    )}
                  </span>
                </div>
              );
            })}
          </div>

          <div className={styles.waitingActions}>
            {!isHost && (!mySlot?.eliminated || Boolean(sessionSummary)) && (
              <button
                className={myReady ? styles.unreadyBtn : styles.readyBtn}
                onClick={handleReady}
              >
                {myReady ? t('game:unready') : t('game:readyBtn')}
              </button>
            )}
            {isHost && (
              <>
                <div className={styles.botPickerGroup}>
                  <select
                    className={styles.botSelect}
                    value={selectedBotType}
                    onChange={(e) => setSelectedBotType(e.target.value)}
                    disabled={roomState.players.length >= roomState.maxPlayers}
                  >
                    <option value="simple">Simple (Heuristic)</option>
                    <option value="monte_carlo">Monte Carlo (EV)</option>
                    <option value="mcts">IS-MCTS (Tree Search)</option>
                    <option value="mccfr">MCCFR (GTO Blueprint)</option>
                    <option value="react">ReAct (LLM Agent)</option>
                  </select>
                  <button
                    className={styles.addBotBtn}
                    onClick={() => handleAddBot(selectedBotType)}
                    disabled={roomState.players.length >= roomState.maxPlayers}
                  >
                    {t('game:addSelectedAI')}
                  </button>
                </div>
                <button
                  className={styles.startBtn}
                  onClick={handleStartGame}
                  disabled={!canStart}
                >
                  {sessionSummary ? t('game:startNewSession') : t('game:startGame')}
                </button>
              </>
            )}
            {isHost && !canStart && roomState.players.length < 2 && (
              <div className={styles.waitingHint}>{t('game:addBotHint')}</div>
            )}
            {isHost && !canStart && roomState.players.length >= 2 && (
              <div className={styles.waitingHint}>{t('game:waitingReady')}</div>
            )}
          </div>
        </div>
      ) : (
        <div className={styles.playLayout}>
          {isReconnectedSpectator && (
            <div className={styles.spectatorBanner} role="status">
              {t('game:spectatingUntilNextHand')}
            </div>
          )}

          <div className={styles.tableStage}>
            <div className={styles.feltTable}>
              <div className={styles.opponentsArc}>
                {opponents.map(p => (
                  <Player
                    key={p.seatId}
                    player={p}
                    isCurrentPlayer={p.seatId === gameState?.currentPlayerId}
                    isSelf={false}
                  />
                ))}
              </div>

              <div className={styles.boardCenter}>
                <Board cards={gameState?.board} pot={displayPot} />
              </div>

              {gameResult && (
                <div className={styles.resultBanner}>
                  <span className={styles.resultTitle}>
                    🏆 {gameResult.winnerSeatId === userId
                      ? t('game:youWon')
                      : t('game:playerWon', { name: gameResult.winnerSeatId })}
                  </span>
                  {gameResult.chipChanges && (() => {
                    const winnerGain = gameResult.chipChanges[gameResult.winnerSeatId];
                    return (
                      <>
                        <span className={styles.resultPot}>
                          {t('game:wonPot', { amount: winnerGain >= 0 ? winnerGain : gameResult.potAmount })}
                        </span>
                        <span className={styles.chipChanges}>
                          {Object.entries(gameResult.chipChanges).map(([id, change]) => (
                            <span key={id} className={change >= 0 ? styles.positive : styles.negative}>
                              {id}: {change >= 0 ? '+' : ''}{change}
                            </span>
                          ))}
                        </span>
                      </>
                    );
                  })()}
                </div>
              )}
            </div>
          </div>

          <div className={styles.cockpit}>
            <section className={`${styles.cockpitCard} ${styles.heroZone} ${isMyTurn ? styles.heroActive : ''}`}>
              {isEliminatedSpectator ? (
                <div className={styles.spectatorBox}>
                  <span className={styles.eliminatedBadge}>{t('game:eliminated')}</span>
                  <div className={styles.spectatorText}>{t('game:spectatorBanner')}</div>
                </div>
              ) : isReconnectedSpectator ? (
                <div className={styles.spectatorBox}>
                  <div className={styles.spectatorText}>{t('game:spectatingUntilNextHand')}</div>
                </div>
              ) : (
                <>
                  <div className={styles.heroCards}>
                    {(self?.holeCards || []).map((c, idx) => (
                      <div key={idx} className={idx === 0 ? styles.heroCardLeft : styles.heroCardRight}>
                        <Card rank={c.rank} suit={c.suit} size="lg" />
                      </div>
                    ))}
                  </div>
                  <div className={styles.heroInfo}>
                    <div className={styles.heroNameRow}>
                      <span className={`${styles.turnDot} ${isMyTurn ? styles.turnDotOn : ''}`} />
                      <span className={styles.heroName}>{self?.seatId || userId}</span>
                      {self?.folded && <span className={styles.foldedTag}>{t('common:folded')}</span>}
                    </div>
                    <div className={styles.heroChips}>${self?.chips ?? 0}</div>
                    {self?.roundContribution > 0 && (
                      <div className={styles.heroBet}>{t('common:bet')}: ${self.roundContribution}</div>
                    )}
                    {self?.handRankDisplay && (
                      <div className={styles.heroRank}>{self.handRankDisplay}</div>
                    )}
                    {self && <PlayerHUD playerId={self.seatId} isSelf={true} />}
                  </div>
                </>
              )}
            </section>

            <section className={`${styles.cockpitCard} ${styles.controlsZone}`}>
              {isSettled ? (
                <div className={styles.waitingArea}>
                  <div className={styles.waitingInfo}>
                    {isHost ? t('game:hostStartHint') : t('game:waitingHostAction')}
                  </div>
                  {isHost && (
                    <button className={styles.startBtn} onClick={handleStartGame}>{t('game:startNext')}</button>
                  )}
                </div>
              ) : isEliminatedSpectator ? (
                <div className={styles.waitingArea}>
                  <div className={styles.spectatorBanner} role="status">{t('game:spectatorBanner')}</div>
                </div>
              ) : (
                <>
                  {actionError && <div className={styles.waitingHint}>{actionError}</div>}
                  <ActionBar
                    gameState={isMyTurn ? gameState : null}
                    actionRequired={actionRequired}
                    userId={userId}
                    onAction={handleAction}
                    disabled={!isMyTurn}
                  />
                </>
              )}
            </section>

            <section className={`${styles.cockpitCard} ${styles.advisorZone}`}>
              <HintPanel
                hint={hint}
                onRequestHint={handleRequestHint}
                canRequest={!isSettled && !isSpectating && !isEliminatedSpectator}
              />
            </section>
          </div>
        </div>
      )}
    </div>
  );
}
