import { useState, type FormEvent } from 'react';
import type { MantenimientoVehiculo, TipoMantenimiento } from '../../types/api';
import { useSimulacion } from '../../estado/SimulacionContext';
import { textoError } from '../../services/apiClient';
import { catalogoService } from '../../services/catalogoService';
import { Boton } from '../ui/Boton';
import { ErrorCarga } from '../ui/Avisos';

const CAMPO = 'w-full rounded-md border border-borde bg-bg px-3 py-2 text-sm text-texto focus:border-mint focus:outline-none';
const ETIQUETA = 'flex flex-col gap-1 text-xs text-texto2';

/** Programa un periodo, en hora simulada, en el que la unidad no estará disponible. */
export function FormularioMantenimiento({ idVehiculo, alRegistrar, cancelar }: {
  idVehiculo: string;
  /** Recibe lo registrado: si el inicio ya pasó, el servidor lo mueve a la hora simulada actual. */
  alRegistrar: (mantenimiento: MantenimientoVehiculo) => void;
  cancelar: () => void;
}) {
  const { snapshot } = useSimulacion();
  const [tipo, setTipo] = useState<TipoMantenimiento>('PREVENTIVO');
  const [inicio, setInicio] = useState(snapshot?.relojSimulado?.slice(0, 16) ?? '');
  const [fin, setFin] = useState('');
  const [guardando, setGuardando] = useState(false);
  const [error, setError] = useState<{ titulo: string; texto: string } | null>(null);

  const enviar = async (e: FormEvent) => {
    e.preventDefault();
    if (!inicio || !fin) {
      setError({ titulo: 'Revisa las fechas', texto: 'Indica la fecha y hora de inicio y fin.' });
      return;
    }
    if (fin <= inicio) {
      setError({ titulo: 'Revisa las fechas', texto: 'La fecha de fin debe ser posterior al inicio.' });
      return;
    }
    setGuardando(true);
    setError(null);
    try {
      alRegistrar(await catalogoService.registrarMantenimiento(idVehiculo, { tipo, fechaInicio: `${inicio}:00`, fechaFin: `${fin}:00` }));
    } catch (causa) {
      setError({ titulo: 'No se pudo programar el mantenimiento', texto: textoError(causa) });
      setGuardando(false);
    }
  };

  return (
    <form onSubmit={enviar} className="@container space-y-3" aria-label={`Programar mantenimiento de ${idVehiculo}`}>
      <label className={ETIQUETA}>
        Tipo de mantenimiento
        <select value={tipo} onChange={(e) => setTipo(e.target.value as TipoMantenimiento)} className={CAMPO}>
          <option value="PREVENTIVO">Preventivo</option>
          <option value="CORRECTIVO">Correctivo</option>
        </select>
      </label>
      <div className="grid gap-3 @min-[420px]:grid-cols-2">
        <label className={ETIQUETA}>
          Inicio (hora simulada)
          <input type="datetime-local" value={inicio} onChange={(e) => setInicio(e.target.value)} className={`${CAMPO} font-mono`} />
        </label>
        <label className={ETIQUETA}>
          Fin (hora simulada)
          <input type="datetime-local" min={inicio || undefined} value={fin} onChange={(e) => setFin(e.target.value)} className={`${CAMPO} font-mono`} />
        </label>
      </div>
      {error && <ErrorCarga titulo={error.titulo} error={error.texto} />}
      <div className="flex justify-end gap-2">
        <Boton type="button" variant="secundario" className="px-3 py-1.5 text-xs" onClick={cancelar} disabled={guardando} disabledReason="Guardando mantenimiento.">Cancelar</Boton>
        <Boton type="submit" className="px-3 py-1.5 text-xs" disabled={guardando} disabledReason="Guardando mantenimiento.">
          {guardando ? 'Guardando…' : 'Programar'}
        </Boton>
      </div>
    </form>
  );
}
