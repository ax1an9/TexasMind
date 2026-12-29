import { useState, useEffect, useMemo, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useWebSocket } from '../context/WebSocketContext';
import Card from '../components/Card';
import DecisionTraceCard from '../components/DecisionTraceCard';
import { getAgentLabel, KNOWN_INTENTS } from '../utils/agentLabels';
import styles from './Replay.module.css';

function hasAiTelemetry(action) {
  if (!action) return false;
  return Boolean(
    action.agentType
    || action.reasoning
    || action.executionPath
    || action.summary
    || action.metrics
    || (action.candidates && action.candidates.length > 0)
    || (action.details && Object.keys(action.details).length > 0)
  );
}

const RANK_BY_VALUE = {
  2: 'TWO', 3: 'THREE', 4: 'FOUR', 5: 'FIVE', 6: 'SIX',
  7: 'SEVEN', 8: 'EIGHT', 9: 'NINE', 10: 'TEN',
  11: 'JACK', 12: 'QUEEN', 13: 'KING', 14: 'ACE',
};

const SUIT_BY_LETTER = {
  H: 'HEARTS', D: 'DIAMONDS', C: 'CLUBS', S: 'SPADES',
};

function parseCardCode(code) {
  if (!code || typeof code !== 'string' || code.length < 2) return null;
  const suitChar = code.slice(-1).toUpperCase();
  const rankNum = Number(code.slice(0, -1));
  const rank = RANK_BY_VALUE[rankNum];
  const suit = SUIT_BY_LETTER[suitChar];
  return rank && suit ? { rank, suit } : null;
}

function visibleBoardCount(phase, totalBoard) {
  if (phase === 'PRE_FLOP') return 0;
  if (phase === 'FLOP') return Math.min(3, totalBoard);
  if (phase === 'TURN') return Math.min(4, totalBoard);
  return totalBoard;
}

export default function Replay({ onBack }) {
  const { t } = useTranslation(['common']);
  const { token, userId } = useWebSocket();
  const [sessions, setSessions] = useState([]);
  const [loading, setLoading] = useState(Boolean(token));
  const [error, setError] = useState(null);
  const [selectedSession, setSelectedSession] = useState(null);
  const [selectedHandNum, setSelectedHandNum] = useState(null);
  const [hand, setHand] = useState(null);
  const [stepIndex, setStepIndex] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [godMode, setGodMode] = useState(true);
  const [showAiReasoning, setShowAiReasoning] = useState(true);
  const [aiListExpanded, setAiListExpanded] = useState(true);
  const [coachType, setCoachType] = useState('monte_carlo');
  const [analysis, setAnalysis] = useState(null);
  const [analyzing, setAnalyzing] = useState(false);
  const analyzeReqIdRef = useRef(0);

  useEffect(() => {
    if (!token) return;
    let cancelled = false;
    fetch('/api/replays/sessions', {
      headers: { Authorization: `Bearer ${token}` },
    })
      .then((res) => (res.ok ? res.json() : Promise.reject(new Error(`HTTP ${res.status}`))))
      .then((data) => {
        if (cancelled) return;
        const list = data.sessions || [];
        setSessions(list);
        if (list.length > 0) {
          setSelectedSession(list[0]);
          if (list[0].handNumbers?.length > 0) {
            setSelectedHandNum(list[0].handNumbers[0]);
          }
        }
        setLoading(false);
      })
      .catch((err) => {
        if (cancelled) return;
        setError(err.message);
        setLoading(false);
      });
    return () => { cancelled = true; };
  }, [token]);

  useEffect(() => {
    analyzeReqIdRef.current += 1;
    if (!token || !selectedSession || !selectedHandNum) {
      return;
    }
    let cancelled = false;
    fetch(`/api/replays/sessions/${encodeURIComponent(selectedSession.sessionId)}/hands/${selectedHandNum}`, {
      headers: { Authorization: `Bearer ${token}` },
    })
      .then((res) => (res.ok ? res.json() : Promise.reject(new Error(`HTTP ${res.status}`))))
      .then((data) => {
        if (cancelled) return;
        setHand(data);
        setStepIndex(0);
        setPlaying(false);
        setAnalysis(null);
        setAnalyzing(false);
        setError(null);
      })
      .catch((err) => {
        if (!cancelled) setError(err.message);
      });
    return () => { cancelled = true; };
  }, [token, selectedSession, selectedHandNum]);

  const actions = useMemo(() => hand?.actions || [], [hand]);
  const maxStep = actions.length;
  const aiActionSteps = useMemo(
    () => actions
      .map((action, idx) => ({ step: idx + 1, action }))
      .filter((item) => hasAiTelemetry(item.action)),
    [actions]
  );

  const handleToggleGodMode = () => {
    setGodMode((prev) => {
      const next = !prev;
      setShowAiReasoning(next);
      return next;
    });
  };

  useEffect(() => {
    if (!playing || stepIndex >= maxStep) {
      return;
    }
    const timer = setTimeout(() => {
      setStepIndex((prev) => {
        const next = Math.min(maxStep, prev + 1);
        if (next >= maxStep) setPlaying(false);
        return next;
      });
    }, 900);
    return () => clearTimeout(timer);
  }, [playing, stepIndex, maxStep]);

  const currentAction = stepIndex > 0 ? actions[stepIndex - 1] : null;
  const currentPhase = stepIndex === 0
    ? 'PRE_FLOP'
    : (stepIndex === maxStep ? 'SETTLED' : (currentAction?.phase || 'PRE_FLOP'));

  const foldedSeats = useMemo(() => {
    const folded = new Set();
    for (let i = 0; i < stepIndex; i++) {
      if (actions[i]?.actionType === 'FOLD') {
        folded.add(actions[i].seatId);
      }
    }
    return folded;
  }, [actions, stepIndex]);

  const boardCards = useMemo(() => {
    const parsed = (hand?.board || []).map(parseCardCode).filter(Boolean);
    const count = visibleBoardCount(currentPhase, parsed.length);
    return parsed.slice(0, count);
  }, [hand, currentPhase]);

  const seatIds = useMemo(() => Object.keys(hand?.holeCards || {}), [hand]);

  const analysisByStep = useMemo(() => {
    const map = {};
    for (const s of analysis?.steps || []) {
      map[s.stepIndex] = s;
    }
    return map;
  }, [analysis]);

  const currentStepReview = stepIndex > 0 ? analysisByStep[stepIndex] : null;

  const handleAnalyzeHand = () => {
    if (!token || !selectedSession || !selectedHandNum || analyzing) return;
    const reqId = ++analyzeReqIdRef.current;
    setAnalyzing(true);
    setError(null);
    const url = `/api/replays/sessions/${encodeURIComponent(selectedSession.sessionId)}/hands/${selectedHandNum}/analyze?agentType=${encodeURIComponent(coachType)}`;
    fetch(url, {
      headers: { Authorization: `Bearer ${token}` },
    })
      .then((res) => (res.ok ? res.json() : Promise.reject(new Error(`HTTP ${res.status}`))))
      .then((data) => {
        if (analyzeReqIdRef.current !== reqId) return;
        setAnalysis(data);
        if (data?.steps?.length > 0 && stepIndex === 0) {
          setStepIndex(data.steps[0].stepIndex);
        }
        setAnalyzing(false);
      })
      .catch((err) => {
        if (analyzeReqIdRef.current !== reqId) return;
        setError(err.message);
        setAnalyzing(false);
      });
  };

  return (
    <div className={styles.replay}>
      <header className={styles.header}>
        <button className={styles.backBtn} onClick={onBack}>{t('common:back')}</button>
        <h2 className={styles.title}>{t('common:replays')}</h2>
        <div className={styles.headerActions}>
          {hand && (
            <div className={styles.coachControls}>
              <select
                className={styles.coachSelect}
                value={coachType}
                onChange={(e) => { setCoachType(e.target.value); setAnalysis(null); }}
              >
                <option value="monte_carlo">Monte Carlo (EV)</option>
                <option value="mccfr">MCCFR (GTO)</option>
                <option value="mcts">IS-MCTS</option>
              </select>
              <button
                className={styles.coachBtn}
                onClick={handleAnalyzeHand}
                disabled={analyzing}
              >
                {analyzing ? t('common:coachAnalyzing') : t('common:coachAnalyzeBtn')}
              </button>
            </div>
          )}
          <button
            type="button"
            aria-pressed={showAiReasoning}
            className={`${styles.toggleBtn} ${showAiReasoning ? styles.toggleActive : ''}`}
            onClick={() => setShowAiReasoning((v) => !v)}
          >
            {showAiReasoning ? t('common:replayHideAiReasoning') : t('common:replayShowAiReasoning')}
          </button>
          <button
            type="button"
            aria-pressed={godMode}
            className={styles.toggleBtn}
            onClick={handleToggleGodMode}
          >
            {godMode ? t('common:replayGodView') : t('common:replaySelfView')}
          </button>
        </div>
      </header>

      {error && <div className={styles.error}>{error}</div>}

      {loading ? (
        <div className={styles.empty}>{t('common:thinking')}</div>
      ) : sessions.length === 0 ? (
        <div className={styles.empty}>{t('common:replayEmpty')}</div>
      ) : (
        <div className={styles.layout}>
          <aside className={styles.sidebar}>
            <div className={styles.sectionLabel}>{t('common:replaySessions')}</div>
            <div className={styles.sessionList}>
              {sessions.map((s) => (
                <button
                  key={s.sessionId}
                  className={`${styles.sessionItem} ${selectedSession?.sessionId === s.sessionId ? styles.activeItem : ''}`}
                  onClick={() => {
                    analyzeReqIdRef.current += 1;
                    setAnalyzing(false);
                    setError(null);
                    setAnalysis(null);
                    setPlaying(false);
                    setStepIndex(0);
                    if (!godMode) setShowAiReasoning(false);
                    setSelectedSession(s);
                    const nextHand = s.handNumbers?.[0] || null;
                    setSelectedHandNum(nextHand);
                    if (!nextHand) setHand(null);
                  }}
                >
                  <div className={styles.sessionTitle}>{s.roomId || s.sessionId}</div>
                  <div className={styles.sessionMeta}>
                    {s.handCount} {t('common:hands')} · {(s.startTime || '').slice(0, 16).replace('T', ' ')}
                  </div>
                </button>
              ))}
            </div>

            {selectedSession?.handNumbers?.length > 0 && (
              <>
                <div className={styles.sectionLabel}>{t('common:replayHands')}</div>
                <div className={styles.handPills}>
                  {selectedSession.handNumbers.map((num) => (
                    <button
                      key={num}
                      className={`${styles.handPill} ${selectedHandNum === num ? styles.activePill : ''}`}
                      onClick={() => {
                        analyzeReqIdRef.current += 1;
                        setAnalyzing(false);
                        setError(null);
                        setAnalysis(null);
                        setPlaying(false);
                        if (!godMode) setShowAiReasoning(false);
                        setSelectedHandNum(num);
                      }}
                    >
                      #{num}
                    </button>
                  ))}
                </div>
              </>
            )}
          </aside>

          <main className={styles.stage}>
            {hand ? (
              <>
                <div className={styles.tableHeader}>
                  <span>#{hand.handNumber} · {currentPhase}</span>
                  <span>{t('common:pot')}: ${hand.totalPot}</span>
                  {stepIndex === maxStep && hand.winnerSeatId && (
                    <span className={styles.winnerBadge}>
                      🏆 {hand.winnerSeatId}{hand.winnerHandRank ? ` (${hand.winnerHandRank})` : ''}
                    </span>
                  )}
                </div>

                <div className={styles.boardRow}>
                  {boardCards.length === 0 ? (
                    <span className={styles.boardPlaceholder}>PRE-FLOP</span>
                  ) : (
                    boardCards.map((c, idx) => <Card key={idx} rank={c.rank} suit={c.suit} />)
                  )}
                </div>

                <div className={styles.seatsGrid}>
                  {seatIds.map((seatId) => {
                    const cards = (hand.holeCards?.[seatId] || []).map(parseCardCode).filter(Boolean);
                    const reveal = godMode || seatId === userId;
                    const isActor = currentAction?.seatId === seatId;
                    const isFolded = foldedSeats.has(seatId);
                    const delta = hand.chipChanges?.[seatId];
                    const startChips = hand.startingChips?.[seatId];
                    return (
                      <div
                        key={seatId}
                        className={`${styles.seatCard} ${isActor ? styles.actorCard : ''} ${isFolded ? styles.foldedCard : ''}`}
                      >
                        <div className={styles.seatTop}>
                          <span>
                            {seatId}
                            {seatId === hand.dealerSeatId && <span className={styles.dealerBadge}>D</span>}
                          </span>
                          {startChips != null && <span className={styles.chips}>${startChips}</span>}
                        </div>
                        <div className={styles.cardRow}>
                          {cards.map((c, idx) => (
                            <Card key={idx} rank={c.rank} suit={c.suit} hidden={!reveal} />
                          ))}
                        </div>
                        {isActor && currentAction && (
                          <div className={styles.actionBadge}>
                            {currentAction.actionType}{currentAction.amount > 0 ? ` $${currentAction.amount}` : ''}
                          </div>
                        )}
                        {stepIndex === maxStep && delta != null && (
                          <div className={delta >= 0 ? styles.gain : styles.loss}>
                            {delta >= 0 ? `+${delta}` : delta}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>

                <div className={styles.controls}>
                  <button onClick={() => { setPlaying(false); setStepIndex(0); }} disabled={stepIndex === 0}>⏮</button>
                  <button onClick={() => { setPlaying(false); setStepIndex((s) => Math.max(0, s - 1)); }} disabled={stepIndex === 0}>◀</button>
                  <button
                    disabled={maxStep === 0}
                    onClick={() => {
                      if (maxStep === 0) return;
                      if (stepIndex >= maxStep) setStepIndex(0);
                      setPlaying((p) => !p);
                    }}
                  >
                    {playing ? '⏸' : '▶'}
                  </button>
                  <button onClick={() => { setPlaying(false); setStepIndex((s) => Math.min(maxStep, s + 1)); }} disabled={stepIndex >= maxStep}>▶|</button>
                  <input
                    type="range"
                    min={0}
                    max={maxStep}
                    value={stepIndex}
                    onChange={(e) => { setPlaying(false); setStepIndex(Number(e.target.value)); }}
                    className={styles.scrubber}
                  />
                  <span className={styles.stepLabel}>{stepIndex}/{maxStep}</span>
                </div>

                {analysis && (
                  <div className={styles.coachSummaryBar}>
                    <span className={styles.coachSummaryLabel}>
                      {t('common:coachReviewTitle')} ({analysis.targetSeatId})
                    </span>
                    {(analysis.steps || []).some((s) => s.evLossBb != null) && (
                      <span className={styles.coachSummaryMetric}>
                        {t('common:coachTotalEvLoss')}: {Number(analysis.totalEvLossBb || 0).toFixed(2)} BB
                      </span>
                    )}
                    <div className={styles.gradePills}>
                      {['BEST', 'GOOD', 'INACCURACY', 'MISTAKE'].map((g) => (
                        (analysis.gradeCounts?.[g] || 0) > 0 && (
                          <span key={g} className={`${styles.gradePill} ${styles[`grade_${g}`]}`}>
                            {t(`common:grade_${g}`)} {analysis.gradeCounts[g]}
                          </span>
                        )
                      ))}
                    </div>
                  </div>
                )}

                {currentStepReview && (
                  <div className={styles.coachStepCard}>
                    <div className={styles.coachStepHeader}>
                      <span className={`${styles.gradePill} ${styles[`grade_${currentStepReview.grade}`]}`}>
                        {t(`common:grade_${currentStepReview.grade}`)}
                      </span>
                      <span className={styles.coachCompare}>
                        {t('common:coachYourMove')}: <strong>{currentStepReview.actualActionType}{currentStepReview.actualAmount > 0 ? ` $${currentStepReview.actualAmount}` : ''}</strong>
                        {' · '}
                        {t('common:coachAiPick')}: <strong>{currentStepReview.recommendedActionType}{currentStepReview.recommendedAmount > 0 ? ` $${currentStepReview.recommendedAmount}` : ''}</strong>
                      </span>
                      {currentStepReview.evLossBb != null && (
                        <span className={styles.coachEvLoss}>
                          {t('common:coachEvLoss')}: {Number(currentStepReview.evLossBb).toFixed(2)} BB
                        </span>
                      )}
                    </div>
                    {currentStepReview.aiRecommendation && (
                      <DecisionTraceCard
                        key={`coach-${selectedSession?.sessionId}-${hand.handNumber}-${stepIndex}`}
                        decision={currentStepReview.aiRecommendation}
                      />
                    )}
                  </div>
                )}

                {currentAction && hasAiTelemetry(currentAction) && (
                  showAiReasoning ? (
                    <DecisionTraceCard
                      key={`act-${selectedSession?.sessionId}-${hand.handNumber}-${stepIndex}`}
                      decision={currentAction}
                    />
                  ) : (
                    <div className={styles.aiHiddenNotice}>
                      <span>{t('common:replayAiHiddenNotice')}</span>
                      <button
                        type="button"
                        className={styles.inlineEnableBtn}
                        onClick={() => setShowAiReasoning(true)}
                      >
                        {t('common:replayShowAiReasoning')}
                      </button>
                    </div>
                  )
                )}

                <div className={styles.timeline}>
                  {actions.map((a, idx) => {
                    const stepReview = analysisByStep[idx + 1];
                    const isAiStep = hasAiTelemetry(a);
                    return (
                      <button
                        key={idx}
                        className={`${styles.timelineItem} ${stepIndex === idx + 1 ? styles.activeStep : ''}`}
                        onClick={() => { setPlaying(false); setStepIndex(idx + 1); }}
                      >
                        <span className={styles.phaseTag}>{a.phase}</span>
                        <span>{a.seatId}</span>
                        <strong>{a.actionType}{a.amount > 0 ? ` $${a.amount}` : ''}</strong>
                        {isAiStep && <span className={styles.aiStepTag}>AI</span>}
                        {stepReview && (
                          <span className={`${styles.gradeDot} ${styles[`gradeDot_${stepReview.grade}`]}`} />
                        )}
                      </button>
                    );
                  })}
                </div>

                {showAiReasoning && aiActionSteps.length > 0 && (
                  <div className={styles.handAiPanel}>
                    <div className={styles.handAiHeader}>
                      <span className={styles.handAiTitle}>
                        {t('common:replayHandAiListTitle')} ({aiActionSteps.length})
                      </span>
                      <button
                        type="button"
                        aria-expanded={aiListExpanded}
                        className={styles.handAiToggle}
                        onClick={() => setAiListExpanded((v) => !v)}
                      >
                        {aiListExpanded ? t('common:collapse') : t('common:expand')}
                      </button>
                    </div>
                    {aiListExpanded && (
                      <div className={styles.handAiList}>
                        {aiActionSteps.map(({ step, action }) => {
                          const intent = typeof action.details?.intent === 'string' ? action.details.intent : null;
                          const isFallback = action.executionPath === 'fallback' || action.details?.fallback === true;
                          const preview = action.summary || action.reasoning || '';
                          return (
                            <button
                              key={step}
                              type="button"
                              className={`${styles.handAiRow} ${stepIndex === step ? styles.handAiRowActive : ''}`}
                              onClick={() => { setPlaying(false); setStepIndex(step); }}
                            >
                              <div className={styles.handAiRowTop}>
                                <span className={styles.handAiStepNum}>#{step}</span>
                                <span className={styles.phaseTag}>{action.phase}</span>
                                <span className={styles.handAiSeat}>{action.seatId}</span>
                                <strong className={styles.handAiAction}>
                                  {action.actionType}{action.amount > 0 ? ` $${action.amount}` : ''}
                                </strong>
                                {intent && (
                                  <span className={`${styles.miniIntent} ${styles[`miniIntent_${intent}`] || ''}`}>
                                    {KNOWN_INTENTS.has(intent) ? t(`common:intent_${intent}`) : intent}
                                  </span>
                                )}
                                {isFallback && (
                                  <span className={styles.miniFallback}>{t('common:badgeFallback')}</span>
                                )}
                                <span className={styles.handAiAgent}>
                                  {getAgentLabel(action.agentType || action.executionPath)}
                                </span>
                              </div>
                              {preview && (
                                <div className={styles.handAiPreview}>{preview}</div>
                              )}
                            </button>
                          );
                        })}
                      </div>
                    )}
                  </div>
                )}
              </>
            ) : (
              <div className={styles.empty}>{t('common:thinking')}</div>
            )}
          </main>
        </div>
      )}
    </div>
  );
}
