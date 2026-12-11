const SUIT_SYMBOLS = {
  HEARTS: '♥',
  DIAMONDS: '♦',
  CLUBS: '♣',
  SPADES: '♠',
};

// Refined 4-color pro poker palette (high contrast, soft on eyes over ivory paper)
const SUIT_COLORS = {
  SPADES: '#171c26',
  HEARTS: '#c92a3e',
  DIAMONDS: '#1f63c7',
  CLUBS: '#158050',
};

const RANK_DISPLAY = {
  TWO: '2', THREE: '3', FOUR: '4', FIVE: '5', SIX: '6',
  SEVEN: '7', EIGHT: '8', NINE: '9', TEN: '10',
  JACK: 'J', QUEEN: 'Q', KING: 'K', ACE: 'A',
};

export function getSuitSymbol(suit) {
  return SUIT_SYMBOLS[suit] || suit;
}

export function getSuitColor(suit) {
  return SUIT_COLORS[suit] || '#171c26';
}

export function getRankDisplay(rank) {
  return RANK_DISPLAY[rank] || rank;
}

export function isRedSuit(suit) {
  return suit === 'HEARTS' || suit === 'DIAMONDS';
}
