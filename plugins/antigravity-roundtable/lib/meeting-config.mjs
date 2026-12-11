// Meeting shape shared by the server and the pane: three seats, each reviewing one colleague in a ring.
export const MEMBERS = ['甲', '乙', '丙'];
export const REVIEWS = { 甲: '乙', 乙: '丙', 丙: '甲' }; // reviewer -> author
// Who acts in response and reply depends on the reviews (lib/peer.mjs participants); a stage nobody needs is skipped.
export const STAGES = ['research', 'blind', 'review', 'response', 'reply'];
// Seat agents take a model tier only: pro is Gemini's top tier, inherit is the model of the user's conversation.
export const SEAT_AGENTS = { 甲: 'roundtable-seat-pro', 乙: 'roundtable-seat-inherit', 丙: 'roundtable-seat-inherit' };
export const SEAT_TIERS = { 'roundtable-seat-pro': 'pro 档', 'roundtable-seat-inherit': '随对话模型' };
