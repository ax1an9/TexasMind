import { useTranslation } from 'react-i18next';
import Card from './Card';
import styles from './Board.module.css';

const SLOT_LABELS = ['Flop', 'Flop', 'Flop', 'Turn', 'River'];

export default function Board({ cards = [], pot }) {
  const { t } = useTranslation(['common']);

  return (
    <div className={styles.board}>
      {pot != null && (
        <div className={styles.pot}>
          <span className={styles.potLabel}>{t('common:pot')}</span>
          <span className={styles.potChip}>◎</span>
          <span className={styles.potValue}>${pot}</span>
        </div>
      )}
      <div className={styles.cards}>
        {[0, 1, 2, 3, 4].map(i => (
          cards[i] ? (
            <Card key={i} rank={cards[i].rank} suit={cards[i].suit} size="md" />
          ) : (
            <div key={i} className={styles.placeholder}>
              <span>{SLOT_LABELS[i]}</span>
            </div>
          )
        ))}
      </div>
    </div>
  );
}
