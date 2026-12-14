import type { AveriaUnidad } from '../../types/api';
import { useParametrosAverias } from '../../estado/SemaforoVehiculos';
import { AVERIAS, duracionEnHoras, reglaAveria, situacionAveria } from '../../utilitarios/averias';
import { formatoCoordenada, horaEnContexto, horasEntre } from '../../utilitarios/formato';
import { FilaEstado, TarjetaEstado } from '../ui/TarjetaEstado';

/** Estado de la avería de una unidad: qué tipo es, en qué etapa está y cuánto le falta. */
export function SeccionAveria({ averia, reloj }: { averia: AveriaUnidad; reloj: string | null }) {
  const parametros = useParametrosAverias();
  const aspecto = AVERIAS[averia.tipo];
  const hora = (iso: string) => horaEnContexto(iso, reloj?.slice(0, 10) ?? null);
  const conTaller = averia.tipo !== 'TIPO1_MENOR';
  const siguiente = averia.enTaller || !conTaller ? averia.horaRetornoEstimada : averia.finInmovilizacion;
  const restante = horasEntre(reloj, siguiente);

  return (
    <TarjetaEstado
      forma={aspecto.forma}
      color={aspecto.color}
      titulo={`${aspecto.nombre}, ${aspecto.gravedad}`}
      situacion={situacionAveria(averia, reloj)}
      explicacion={reglaAveria(averia.tipo, parametros)}
    >
      <FilaEstado k="Ocurrió" v={`${hora(averia.fechaOcurrencia)} en ${formatoCoordenada(averia.x, averia.y)}`} />
      <FilaEstado k="Inmovilizada hasta" v={hora(averia.finInmovilizacion)} />
      {conTaller && <FilaEstado k="En taller hasta" v={`${hora(averia.horaRetornoEstimada)}, almacén central`} />}
      <FilaEstado
        k="Tiempo restante"
        v={restante == null ? 'Sin dato' : (
          <>
            {duracionEnHoras(Math.max(0, restante))}{' '}
            <span className="font-sans text-texto2">{averia.enTaller || !conTaller ? 'para volver a operar' : 'para pasar al taller'}</span>
          </>
        )}
      />
    </TarjetaEstado>
  );
}
