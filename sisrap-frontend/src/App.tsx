import { SimulacionProvider, useSimulacion } from './estado/SimulacionContext';
import { useVista } from './estado/NavegacionApp';
import { Cabecera } from './components/Cabecera';
import { SelectorEscenario } from './pages/SelectorEscenario';
import { EscenarioDashboard } from './pages/EscenarioDashboard';
import { ResultadoCorrida } from './pages/ResultadoCorrida';
import { Mantenimiento } from './pages/Mantenimiento';
import { ErrorCarga } from './components/ui/Avisos';

function Aplicacion() {
  const vista = useVista();
  const { errorEstado, snapshot, conexion } = useSimulacion();

  // overflow-clip, no hidden: con hidden el navegador todavía puede desplazar la
  // página al enfocar un control, y el mapa se corría hacia arriba.
  return (
    <div className="h-dvh flex flex-col bg-bg text-texto overflow-clip">
      {/* Operación es un visualizador: lleva su propio menú flotante para darle todo el alto al mapa. */}
      {vista.nombre === 'operacion' ? <EscenarioDashboard /> : (
        <>
          <Cabecera vista={vista} />
          {/* Se conserva al cambiar entre estas vistas: el fundido solo se ve al salir de Operación. */}
          <div className="flex min-h-0 flex-1 flex-col motion-safe:animate-aparecer">
            {/* Backend inalcanzable: se informa en todas las vistas, sin datos de respaldo. */}
            {errorEstado && !snapshot && conexion !== 'ABIERTA' && vista.nombre !== 'resultado' && (
              <div className="px-4 pt-3">
                <ErrorCarga titulo="Sin conexión con el backend de SisRap" error={errorEstado} reintentar={() => window.location.reload()} />
              </div>
            )}

            {(vista.nombre === 'selector' || vista.nombre === 'datos') && <SelectorEscenario datosDelCaso={vista.nombre === 'datos'} />}
            {vista.nombre === 'resultado' && <ResultadoCorrida />}
            {vista.nombre === 'mantenimiento' && <Mantenimiento pestana={vista.pestana} />}
          </div>
        </>
      )}
    </div>
  );
}

export default function App() {
  return (
    <SimulacionProvider>
      <Aplicacion />
    </SimulacionProvider>
  );
}
