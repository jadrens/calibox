interface SwitchProps {
  checked: boolean;
  onChange: (checked: boolean) => void;
  disabled?: boolean;
  label?: string;
}

export function Switch({ checked, onChange, disabled = false, label }: SwitchProps) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      className={`m-switch ${checked ? 'checked' : ''}`}
      onClick={() => onChange(!checked)}
    >
      <span className="m-switch-thumb" />
    </button>
  );
}
