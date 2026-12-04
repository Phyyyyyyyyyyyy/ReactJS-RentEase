import { useState } from 'react';

// The headline and blurb beside the sign-in and sign-up forms. One is picked at random
// each time the page loads, so returning visitors see something different.

export const LOGIN_TAGLINES = [
  {
    title: 'Find a unit, pay rent with GCash, keep every receipt.',
    body: 'Tenants apply and pay from their phone. Owners confirm each payment, and both see the same balance.',
  },
  {
    title: 'Rent day, without the chasing.',
    body: 'Tenants pay with GCash in a few taps. Owners see it come in and confirm it, and nobody has to send a reminder text.',
  },
  {
    title: 'One balance. Both sides agree on it.',
    body: 'Every payment a tenant makes and every one an owner confirms lands in the same ledger, so there is nothing to argue about.',
  },
  {
    title: 'Every peso, on the record.',
    body: 'Each payment keeps its receipt, so tenants and owners can look back at any month in seconds.',
  },
  {
    title: 'Your next home is a few taps away.',
    body: 'Browse units, apply from your phone, and once you move in, pay rent from the same place.',
  },
  {
    title: 'Hello :3',
    body: 'Welcome back to RentEase. Sign in to see your units, payments and receipts.',
  },
  {
    title: 'RentEase, Yeah...',
    body: 'Applications, GCash payments and receipts, all in one place. Sign in and pick up where you left off.',
  },
  {
    title: 'Less paperwork. More home.',
    body: 'Applications, payments and receipts live in one place, for tenants, owners and property managers alike.',
  },
];

// Sign-up always has to say a referral code is needed, so only the headline changes.
const REGISTER_BODY = 'Get one from a RentEase administrator. The code decides whether your account is for a tenant, a property owner, or a property manager.';

export const REGISTER_TAGLINES = [
  { title: "You'll need a referral code to join.", body: REGISTER_BODY },
  { title: 'Got a referral code? You’re almost in.', body: REGISTER_BODY },
  { title: 'Welcome in. Bring your referral code.', body: REGISTER_BODY },
  { title: 'Renting gets easier from here.', body: `First, you'll need a referral code. ${REGISTER_BODY}` },
  { title: 'Join your building on RentEase.', body: `You'll need a referral code. ${REGISTER_BODY}` },
];

// Picks one item when the page mounts and keeps it for that visit (no flicker on re-render).
export function useRandomPick(items) {
  const [pick] = useState(() => items[Math.floor(Math.random() * items.length)]);
  return pick;
}
