import { formatoDecimal } from '../../utilitarios/formato';

export type EstadoIndicadorGlobal = 'VERDE' | 'AMARILLO' | 'ROJO' | null;

interface Props {
  titulo: string;
  porcentaje: number | null;
  estado: EstadoIndicadorGlobal;
  detalle: string;
}

const APARIENCIA = {
  VERDE: { clase: 'text-mint' },
  AMARILLO: { clase: 'text-ambar' },
  ROJO: { clase: 'text-rojo' },
} as const;

export function IndicadorSemaforoGlobal({ titulo, porcentaje, estado, detalle }: Props) {
  const apariencia = estado ? APARIENCIA[estado] : null;
  const porcentajeTexto = porcentaje == null ? '—' : `${formatoDecimal(porcentaje)}%`;

  return (
    <section
      className="shrink-0 rounded-md border border-borde bg-panel2/70 px-2 py-1.5 space-y-1"
      aria-label={`Indicador global: ${titulo}, ${porcentajeTexto}`}
    >
      <div className="flex items-center justify-between gap-2">
        <span className="text-[11px] font-semibold text-texto">{titulo}</span>
        <span className={`font-mono text-sm font-bold ${apariencia?.clase ?? 'text-texto2'}`}>
          {porcentajeTexto}
        </span>
      </div>
      <p className="text-[10px] leading-snug text-texto2">{detalle}</p>
    </section>
  );
}
