import { useState, type FormEvent } from 'react';
import type { TipoAveria } from '../../types/api';
import { useParametrosAverias } from '../../estado/SemaforoVehiculos';
import { useSimulacion } from '../../estado/SimulacionContext';
import { textoError } from '../../services/apiClient';
import { catalogoService } from '../../services/catalogoService';
import { AVERIAS, ORDEN_AVERIAS, reglaAveria } from '../../utilitarios/averias';
import { corridaActiva } from '../../utilitarios/escenarios';
import { formatoFechaHora } from '../../utilitarios/formato';
import { estaAveriado, estaEnMantenimiento } from '../../utilitarios/vehiculos';
import { IconoMapaSvg } from '../iconos';
import { Boton } from '../ui/Boton';
import { ErrorCarga } from '../ui/Avisos';

/** Por qué no se puede registrar ahora una avería en esta unidad; null si se puede. */
export function useBloqueoAveria(estadoUnidad: string | null | undefined): string | null {
  const { snapshot, sesion } = useSimulacion();
  if (!corridaActiva(snapshot)) return 'Las averías se registran durante una corrida.';
  if (sesion.fase === 'CARGANDO') return 'Preparando la sesión.';
  if (sesion.fase === 'ERROR') return 'No hay una sesión disponible con el servidor.';
  if (estaAveriado(estadoUnidad)) return 'La unidad ya está averiada.';
  if (estaEnMantenimiento(estadoUnidad)) return 'La unidad está en mantenimiento.';
  return null;
}

/**
 * Registro de una avería en el instante simulado actual. Cualquier sesión
 * válida puede hacerlo, controle o no la corrida.
 */
export function FormularioAveria({ idVehiculo, estadoUnidad, alRegistrar, cancelar }: {
  idVehiculo: string;
  estadoUnidad: string | null | undefined;
  alRegistrar: () => void;
  cancelar: () => void;
}) {
  const { snapshot } = useSimulacion();
  const parametros = useParametrosAverias();
  const [tipo, setTipo] = useState<TipoAveria>('TIPO1_MENOR');
  const [enviando, setEnviando] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const bloqueo = useBloqueoAveria(estadoUnidad);
  const reloj = snapshot?.relojSimulado ?? null;

  const enviar = async (e: FormEvent) => {
    e.preventDefault();
    if (bloqueo || enviando || !reloj) return;
    setEnviando(true);
    setError(null);
    try {
      await catalogoService.registrarAveria(idVehiculo, tipo, reloj);
      alRegistrar();
    } catch (causa) {
      setError(textoError(causa));
      setEnviando(false);
    }
  };

  return (
    <form onSubmit={enviar} className="space-y-2" aria-label={`Registrar avería de ${idVehiculo}`}>
      <fieldset className="space-y-1.5">
        <legend className="mb-1 text-xs text-texto2">
          Ocurre ahora, <span className="font-mono text-texto">{formatoFechaHora(reloj)}</span> (hora simulada)
        </legend>
        {ORDEN_AVERIAS.map((opcion) => {
          const { nombre, gravedad, forma } = AVERIAS[opcion];
          const elegida = tipo === opcion;
          return (
            <label
              key={opcion}
              className={`flex cursor-pointer items-start gap-2 rounded-md border px-2 py-1.5 ${elegida ? 'border-mint bg-mint/10' : 'border-borde bg-bg hover:border-texto2'}`}
            >
              <input type="radio" name={`averia-${idVehiculo}`} checked={elegida} onChange={() => setTipo(opcion)} className="mt-1.5 accent-mint" />
              <IconoMapaSvg forma={forma} tamano={24} />
              <span className="min-w-0">
                <span className="block text-[13px] font-semibold text-texto">{nombre}, {gravedad}</span>
                <span className="block text-[11px] leading-snug text-texto2">{reglaAveria(opcion, parametros)}</span>
              </span>
            </label>
          );
        })}
      </fieldset>
      {error && <ErrorCarga titulo="No se pudo registrar la avería" error={error} />}
      {bloqueo && !enviando && <p className="text-xs text-ambar">{bloqueo}</p>}
      <div className="flex justify-end gap-2">
        <Boton type="button" variant="secundario" className="px-3 py-1.5 text-xs" onClick={cancelar}>Cancelar</Boton>
        <Boton type="submit" className="px-3 py-1.5 text-xs" disabled={enviando || bloqueo != null} disabledReason={enviando ? 'Solicitud en curso.' : bloqueo ?? undefined}>
          {enviando ? 'Registrando…' : 'Registrar avería'}
        </Boton>
      </div>
    </form>
  );
}
