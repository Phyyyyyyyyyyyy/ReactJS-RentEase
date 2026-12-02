/**
 * Reading uploaded files with AI: an owner's listing (flyer, PDF, notes) becomes a
 * property-and-units draft, and a tenant's GCash receipt screenshot becomes the
 * amount, reference number and date of their payment.
 *
 * The AI only fills in forms. Nothing here saves anything: the owner reviews the draft
 * and the tenant submits the payment form, and both still go through the normal
 * validation. Everything the AI returns is cleaned below before it is used.
 */
import ExcelJS from 'exceljs';
import { imageType } from './lib/files.js';
import { today } from './lib/format.js';
import { PROPERTY_TYPES } from './routes/properties.js';

export const MAX_AI_FILE_BYTES = 5 * 1024 * 1024;
const MAX_TEXT_CHARS = 20_000;
const MAX_UNITS = 50;
const MAX_SHEETS = 5;
const MAX_ROWS = 300;

const IMAGE_MIME = { jpg: 'image/jpeg', png: 'image/png', webp: 'image/webp' };

/**
 * The text of an Excel workbook (.xlsx): each sheet's rows, cells separated by tabs.
 * Only the first few sheets and rows are read. Returns '' if the file can't be read.
 */
export async function spreadsheetText(buffer) {
  try {
    const workbook = new ExcelJS.Workbook();
    await workbook.xlsx.load(buffer);
    const parts = [];
    for (const sheet of workbook.worksheets.slice(0, MAX_SHEETS)) {
      const lines = [];
      sheet.eachRow({ includeEmpty: false }, (row, number) => {
        if (number > MAX_ROWS) return;
        const cells = [];
        row.eachCell({ includeEmpty: true }, (cell) => cells.push(String(cell.text ?? '').replace(/\s+/g, ' ').trim()));
        if (cells.some(Boolean)) lines.push(cells.join('\t'));
      });
      if (lines.length) parts.push(`Sheet: ${sheet.name}\n${lines.join('\n')}`);
    }
    return parts.join('\n\n').slice(0, MAX_TEXT_CHARS).trim();
  } catch {
    return '';
  }
}

const isZip = (b) => b.subarray(0, 4).equals(Buffer.from([0x50, 0x4b, 0x03, 0x04]));
const isOldOfficeFile = (b) => b.subarray(0, 8).equals(Buffer.from([0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1]));

/**
 * What kind of file this is, from its contents (not just its name): an image, a PDF,
 * an Excel workbook (.xlsx), or plain text (.txt/.csv/.md). Returns { mimeType, data }
 * for images and PDFs, { text } for spreadsheets and text files, or { error } / null
 * if it can't be used.
 */
export async function readableFile(file, { allowDocuments = true } = {}) {
  const buffer = file?.buffer;
  if (!buffer?.length) return null;
  const image = IMAGE_MIME[imageType(file)];
  if (image) return { mimeType: image, data: buffer.toString('base64') };
  if (!allowDocuments) return null;
  const name = file.originalname || '';
  if (buffer.subarray(0, 5).toString('latin1') === '%PDF-') {
    return { mimeType: 'application/pdf', data: buffer.toString('base64') };
  }
  if (/\.xlsx$/i.test(name) && isZip(buffer)) {
    const text = await spreadsheetText(buffer);
    return text ? { text } : { error: "Couldn't read that spreadsheet. Check that it isn't empty or password-protected." };
  }
  if (/\.xls$/i.test(name) && isOldOfficeFile(buffer)) {
    return { error: 'This is an old Excel file (.xls). In Excel, choose File > Save As > Excel Workbook (.xlsx), then upload that.' };
  }
  if (/\.(txt|csv|md)$/i.test(name) && !buffer.includes(0)) {
    const text = buffer.toString('utf8').slice(0, MAX_TEXT_CHARS).trim();
    return text ? { text } : null;
  }
  return null;
}

// ------------------------------------------------------------ owner: listings

export const PROPERTY_PROMPT = `You read rental listings for RentEase, a property management app in the Philippines.
The attached file (a photo, PDF, spreadsheet or text) describes one rental property (a building, house or boarding house) and possibly its units or rooms.
Fill in the JSON fields from what the file says. Rules:
- Use only information in the file. If something isn't stated, use "" for text and 0 for numbers. Never guess an address or a rent.
- property_type must be one of: ${PROPERTY_TYPES.map(([value]) => value).join(', ')}; or "" if unclear.
- Write the property name and description in normal capitalization ("Lahug Student Boarding House"), not ALL CAPS.
- city is the city or municipality only (e.g. "Cebu City"). address is the street, barangay or building.
- amenities is a short comma-separated list (e.g. "Wi-Fi, Parking, CCTV").
- description: one to three sentences for tenants, based on the file.
- units: one entry per unit or room listed. monthly_rent is in pesos as a plain number (₱8,500/mo becomes 8500).
  floor_area is in square meters. If the file shows several identical units with a count, list each one
  with a numbered name (e.g. "Room 1", "Room 2"). If no units are described, return an empty list.`;

export const PROPERTY_SCHEMA = {
  type: 'object',
  properties: {
    property: {
      type: 'object',
      properties: {
        name: { type: 'string' },
        property_type: { type: 'string' },
        address: { type: 'string' },
        city: { type: 'string' },
        description: { type: 'string' },
        amenities: { type: 'string' },
      },
      required: ['name', 'property_type', 'address', 'city', 'description', 'amenities'],
    },
    units: {
      type: 'array',
      items: {
        type: 'object',
        properties: {
          name: { type: 'string' },
          bedrooms: { type: 'integer' },
          bathrooms: { type: 'integer' },
          floor_area: { type: 'integer' },
          monthly_rent: { type: 'number' },
        },
        required: ['name', 'bedrooms', 'bathrooms', 'floor_area', 'monthly_rent'],
      },
    },
  },
  required: ['property', 'units'],
};

const text = (value, max) => (typeof value === 'string' ? value.replace(/\s+/g, ' ').trim().slice(0, max) : '');
const count = (value) => (Number.isFinite(Number(value)) && Number(value) >= 0 ? String(Math.round(Number(value))) : '0');
const pesos = (value) => {
  const n = Number(value);
  return Number.isFinite(n) && n > 0 && n < 100_000_000 ? String(Math.round(n * 100) / 100) : '';
};

/** Turn the AI's answer into form values the owner's review page can use. */
export function cleanPropertyDraft(raw) {
  const p = raw?.property || {};
  const types = new Set(PROPERTY_TYPES.map(([value]) => value));
  const property = {
    name: text(p.name, 150),
    property_type: types.has(p.property_type) ? p.property_type : '',
    address: text(p.address, 255),
    city: text(p.city, 100),
    description: typeof p.description === 'string' ? p.description.trim().slice(0, 2000) : '',
    amenities: text(p.amenities, 255),
  };
  const seen = new Set();
  const units = (Array.isArray(raw?.units) ? raw.units : []).slice(0, MAX_UNITS).map((u, i) => {
    let name = text(u?.name, 100) || `Unit ${i + 1}`;
    if (seen.has(name.toLowerCase())) name = `${name} (${i + 1})`.slice(0, 100);
    seen.add(name.toLowerCase());
    return {
      name,
      bedrooms: count(u?.bedrooms),
      bathrooms: count(u?.bathrooms ?? 1),
      floor_area: count(u?.floor_area),
      monthly_rent: pesos(u?.monthly_rent),
    };
  });
  return { property, units };
}

// ---------------------------------------------------------- tenant: receipts

export const RECEIPT_PROMPT = `You read GCash payment receipts (screenshots from the GCash app in the Philippines).
Fill in the JSON fields from the screenshot. Rules:
- is_gcash_receipt: true only if this is a GCash "sent" / "express send" / "pay QR" receipt or transaction details screen.
- amount: the amount sent in pesos as a plain number (₱8,500.00 becomes 8500). Not the fee or the balance.
- reference_number: the "Ref No." digits only, without spaces.
- date: the transaction date as YYYY-MM-DD.
- recipient_name and recipient_number: who the money was sent to, exactly as shown (numbers may be partly hidden).
- If a field isn't visible, use "" for text and 0 for the amount. Never guess.`;

export const RECEIPT_SCHEMA = {
  type: 'object',
  properties: {
    is_gcash_receipt: { type: 'boolean' },
    amount: { type: 'number' },
    reference_number: { type: 'string' },
    date: { type: 'string' },
    recipient_name: { type: 'string' },
    recipient_number: { type: 'string' },
  },
  required: ['is_gcash_receipt', 'amount', 'reference_number', 'date', 'recipient_name', 'recipient_number'],
};

const lastDigits = (value, n = 4) => String(value || '').replace(/\D/g, '').slice(-n);

/**
 * Clean the AI's reading of a receipt, and list anything that looks wrong
 * (another recipient, a reused reference). The owner still confirms every payment.
 */
export function cleanReceipt(raw, { ownerNumber }) {
  const warnings = [];
  if (!raw?.is_gcash_receipt) {
    return { fields: {}, warnings: ["This doesn't look like a GCash receipt. Fill in the form yourself."] };
  }
  const reference = String(raw.reference_number || '').replace(/\D/g, '');
  const date = /^\d{4}-\d{2}-\d{2}$/.test(raw.date || '') && !Number.isNaN(Date.parse(raw.date)) && raw.date <= today()
    ? raw.date : '';
  const fields = {
    amount: pesos(raw.amount),
    reference_number: reference.length === 13 ? reference : '',
    paid_on: date,
  };
  if (!fields.amount) warnings.push("Couldn't read the amount. Enter it yourself.");
  if (!fields.reference_number) warnings.push("Couldn't read a 13-digit reference number. Enter it from the receipt.");
  if (!fields.paid_on) warnings.push("Couldn't read the date. Check the date sent.");
  const shown = lastDigits(raw.recipient_number);
  if (shown.length === 4 && ownerNumber && shown !== lastDigits(ownerNumber)) {
    warnings.push(`The receipt shows a different GCash number (ending ${shown}). Make sure you paid your owner.`);
  }
  return { fields, warnings };
}
