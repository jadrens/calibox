import { memo } from 'react';
import { formatSpeedParts } from '~/utils/format';

const DIGITS = [...'0123456789'];

/** Every digit is a column of 0 to 9 that slides to the next one. */
export const Speed = memo(function Speed({ value }: { value: number }) {
  const { value: text, unit } = formatSpeedParts(value);
  const point = text.indexOf('.');
  // Ones stay ones when the number gets longer, so that only digits that change move.
  const ones = point < 0 ? text.length : point;
  return (
    <b role="img" aria-label={`${text} ${unit}`}>
      <span className="speed-value">
        {[...text].map((char, i) =>
          char === '.' ? (
            <span key="point">.</span>
          ) : (
            <span key={ones - i} className="digit">
              <span style={{ transform: `translateY(${-10 * Number(char)}%)` }}>
                {DIGITS.map((digit) => (
                  <span key={digit}>{digit}</span>
                ))}
              </span>
            </span>
          ),
        )}
      </span>
      <span className="speed-unit">
        <span key={unit}>{unit}</span>
      </span>
    </b>
  );
});
