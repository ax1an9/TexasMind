import { getSuitSymbol, getSuitColor, getRankDisplay } from '../utils/cardDisplay';
import styles from './Card.module.css';

export default function Card({ rank, suit, hidden = false, size = 'md' }) {
  const sizeClass = size === 'lg' ? styles.lg : size === 'sm' ? styles.sm : styles.md;

  if (hidden || !rank) {
    return (
      <div className={`${styles.card} ${sizeClass} ${styles.back}`} aria-label="Hidden card">
        <div className={styles.backInner}>
          <div className={styles.backEmblem}>♠</div>
        </div>
      </div>
    );
  }

  const color = getSuitColor(suit);
  const symbol = getSuitSymbol(suit);
  const display = getRankDisplay(rank);

  return (
    <div className={`${styles.card} ${sizeClass} ${styles.face}`} style={{ color }}>
      <div className={styles.cornerTop}>
        <span className={styles.cornerRank}>{display}</span>
        <span className={styles.cornerSuit}>{symbol}</span>
      </div>
      <div className={styles.centerSuit}>{symbol}</div>
      <div className={styles.cornerBottom} aria-hidden="true">
        <span className={styles.cornerRank}>{display}</span>
      </div>
    </div>
  );
}
