import { useMemo } from 'react';
import type { AlmacenOperativo, VehiculoSnapshot } from '../../types/api';
import { useRangosAlmacenes, useRangosSemaforo } from '../../estado/SemaforoVehiculos';
import { formatoEntero } from '../../utilitarios/formato';
import { ocupacionAlmacenes, ocupacionFlota } from '../../utilitarios/ocupacion';
import { describirNivel } from '../../utilitarios/semaforo';
import { ValorOcupacion } from '../panel/IndicadorSemaforoGlobal';

/** Ocupación de toda la flota y de los almacenes, siempre a la vista. Un clic abre el detalle. */
export function IndicadoresGlobales({ vehiculos, almacenes, abrirIndicadores }: {
  vehiculos: VehiculoSnapshot[];
  almacenes: AlmacenOperativo[];
  abrirIndicadores: () => void;
}) {
  const rangosFlota = useRangosSemaforo();
  const rangosAlmacenes = useRangosAlmacenes();
  const flota = useMemo(() => ocupacionFlota(vehiculos, rangosFlota), [vehiculos, rangosFlota]);
  const stock = useMemo(() => ocupacionAlmacenes(almacenes, rangosAlmacenes), [almacenes, rangosAlmacenes]);

  const ayudaFlota = [
    `${formatoEntero(flota.paquetes)} de ${formatoEntero(flota.capacidad)} paquetes a bordo`,
    `${flota.operativas} UT operativas: no cuenta averiadas ni en mantenimiento`,
    `UT en ruta: ${flota.enRuta} de ${flota.total}`,
    flota.nivel && describirNivel('unidades', flota.nivel, rangosFlota),
  ];
  const ayudaAlmacenes = [
    `${formatoEntero(stock.paquetes)} de ${formatoEntero(stock.capacidad)} paquetes en ${stock.intermedios} almacenes intermedios`,
    'El central no cuenta: su stock es ilimitado',
    stock.nivel && describirNivel('almacenes', stock.nivel, rangosAlmacenes),
  ];

  return (
    <button
      type="button"
      onClick={abrirIndicadores}
      className="w-[264px] space-y-0.5 rounded-lg border border-borde bg-panel/90 px-3 py-2 text-left text-sm shadow-lg hover:border-texto2"
    >
      <span className="flex items-baseline justify-between gap-3" title={texto(ayudaFlota)}>
        <span className="text-texto">Flota</span>
        <ValorOcupacion ocupacion={flota} medida="unidades" />
      </span>
      <span className="flex items-baseline justify-between gap-3" title={texto(ayudaAlmacenes)}>
        <span className="text-texto">Almacenes</span>
        <ValorOcupacion ocupacion={stock} medida="almacenes" />
      </span>
      <span className="sr-only">Abrir los indicadores</span>
    </button>
  );
}

const texto = (lineas: Array<string | null>) => lineas.filter(Boolean).join('\n');
