interface Punto {
  x: number;
  y: number;
}

/** Puntos que se van marcando en el mapa para registrar un pedido o un bloqueo, ya en píxeles. */
export function PuntosElegidos({ puntos, unidos, valido }: {
  puntos: Punto[];
  /** Un bloqueo une sus puntos; un pedido es uno solo. */
  unidos: boolean;
  valido: boolean;
}) {
  if (puntos.length === 0) return null;
  return (
    <svg className="pointer-events-none absolute inset-0 z-[4] h-full w-full" aria-hidden="true">
      {unidos && puntos.length > 1 && (
        <polyline
          points={puntos.map((p) => `${p.x},${p.y}`).join(' ')}
          fill="none"
          strokeWidth={4}
          strokeDasharray="8 5"
          strokeLinecap="round"
          strokeLinejoin="round"
          className={valido ? 'stroke-mint' : 'stroke-rojo'}
        />
      )}
      {puntos.map((p, i) => (
        <g key={i}>
          <circle cx={p.x} cy={p.y} r={11} strokeWidth={2} className="fill-bg stroke-texto" />
          <text x={p.x} y={p.y + 4.5} textAnchor="middle" fontSize={13} fontWeight={700} className="fill-texto">{i + 1}</text>
        </g>
      ))}
    </svg>
  );
}
