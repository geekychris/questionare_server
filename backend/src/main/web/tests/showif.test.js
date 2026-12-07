import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { visibleSet, invalidRules } from '/r/assets/showif.js';

// The same file ShowIfEvaluatorTest.java runs: the two implementations cannot drift apart.
const cases = JSON.parse(readFileSync(resolve(__dirname, '../../../test/resources/showif-cases.json'), 'utf8'));

describe('show-if rules (shared fixture)', () => {
  it('has the fixture', () => expect(cases.length).toBeGreaterThan(15));

  for (const c of cases) {
    it(c.name, () => {
      if (c.visible) {
        expect([...visibleSet(c.questions, c.answers || {})]).toEqual(c.visible);
      }
      expect(invalidRules(c.questions)).toEqual(c.errors);
    });
  }
});
