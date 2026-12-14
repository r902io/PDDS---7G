import type { VehiculoSnapshot } from '../../types/api';
import { useConsulta } from '../../hooks/useConsulta';
import { catalogoService } from '../../services/catalogoService';
import { duracionEnHoras } from '../../utilitarios/averias';
import { formatoHora, horaEnContexto, horasEntre } from '../../utilitarios/formato';
import { estaEnMantenimiento } from '../../utilitarios/vehiculos';
import { SeccionAveria } from '../averias/SeccionAveria';
import { FilaEstado, TarjetaEstado } from '../ui/TarjetaEstado';

/** Estado que el mapa marca con un icono propio, explicado y en grande. Nada si la unidad opera con normalidad. */
export function EstadoUnidad({ unidad, reloj }: { unidad: VehiculoSnapshot; reloj: string | null }) {
  if (unidad.averia) return <SeccionAveria averia={unidad.averia} reloj={reloj} />;
  if (estaEnMantenimiento(unidad.estado)) return <SeccionMantenimiento idVehiculo={unidad.idVehiculo} reloj={reloj} />;
  if (unidad.enRefrigerio && unidad.refrigerioInicio && unidad.refrigerioFin) {
    return <SeccionRefrigerio inicio={unidad.refrigerioInicio} fin={unidad.refrigerioFin} reloj={reloj} />;
  }
  return null;
}

function SeccionRefrigerio({ inicio, fin, reloj }: { inicio: string; fin: string; reloj: string | null }) {
  return (
    <TarjetaEstado
      forma="refrigerio"
      color="var(--color-texto2)"
      titulo="En refrigerio"
      situacion={`detenida hasta ${formatoHora(fin)}`}
      explicacion={`Descansa ${duracionEnHoras(horasEntre(inicio, fin) ?? 1)} en el lugar donde está y después vuelve a operar.`}
    >
      <FilaEstado k="Empezó" v={formatoHora(inicio)} />
      <TiempoRestante desde={reloj} hasta={fin} />
    </TarjetaEstado>
  );
}

function SeccionMantenimiento({ idVehiculo, reloj }: { idVehiculo: string; reloj: string | null }) {
  const { datos } = useConsulta((s) => catalogoService.mantenimientos(idVehiculo, s), `mantenimiento-${idVehiculo}`);
  const actual = datos?.find((m) => m.activo && (horasEntre(m.fechaInicio, reloj) ?? -1) >= 0 && (horasEntre(reloj, m.fechaFin) ?? -1) > 0);
  const hora = (iso: string) => horaEnContexto(iso, reloj?.slice(0, 10) ?? null);
  return (
    <TarjetaEstado
      forma="mantenimiento"
      color="#38bdf8"
      titulo={actual ? `Mantenimiento ${actual.tipo === 'PREVENTIVO' ? 'preventivo' : 'correctivo'}` : 'En mantenimiento'}
      situacion={actual ? `fuera de servicio hasta ${hora(actual.fechaFin)}` : 'fuera de servicio'}
      explicacion="No recibe pedidos hasta que termine. Si salió con carga, la devuelve al almacén central."
    >
      {actual && (
        <>
          <FilaEstado k="Empezó" v={hora(actual.fechaInicio)} />
          <TiempoRestante desde={reloj} hasta={actual.fechaFin} />
        </>
      )}
    </TarjetaEstado>
  );
}

function TiempoRestante({ desde, hasta }: { desde: string | null; hasta: string }) {
  const horas = horasEntre(desde, hasta);
  return <FilaEstado k="Tiempo restante" v={horas == null ? 'Sin dato' : duracionEnHoras(Math.max(0, horas))} />;
}
