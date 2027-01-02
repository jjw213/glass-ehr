export function SettlementYearField({ year, onChange, thisYear, firstYear }: {
  year: number; onChange: (year: number) => void; thisYear: number; firstYear: number;
}) {
  const years = Array.from({ length: thisYear - firstYear + 1 }, (_, i) => thisYear - i);
  return (
    <div className="form__row">
      <label className="field"><span className="field__label">귀속연도</span>
        <select className="input" value={year} onChange={(e) => onChange(Number(e.target.value))} aria-label="귀속연도">
          {years.map((y) => <option key={y} value={y}>{y}년 귀속</option>)}
        </select></label>
    </div>
  );
}
