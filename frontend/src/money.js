const money = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

export function formatAmount(minor) {
  return money.format(minor / 100);
}

export function minorAmount(value) {
  if (!/^\d{1,8}(\.\d{1,2})?$/.test(value)) {
    throw new Error('Enter an amount in INR with up to two decimal places.');
  }
  const [whole, fraction = ''] = value.split('.');
  return Number(whole) * 100 + Number(fraction.padEnd(2, '0'));
}
