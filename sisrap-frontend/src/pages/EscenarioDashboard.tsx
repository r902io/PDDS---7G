import { useCallback, useEffect, useMemo, useRef, useState, type CSSProperties, type RefObject } from 'react';
import type { AlmacenOperativo, PedidoOperativo, VehiculoSnapshot } from '../types/api';
import { SemaforoProvider, useRangosAlmacenes, useRangosSemaforo, clasificarVehiculo } from '../estado/SemaforoVehiculos';
import { useSimulacion } from '../estado/SimulacionContext';
import { useFiltrosOperacion } from '../estado/filtros';
import { catalogoService } from '../services/catalogoService';
import { apiFetch } from '../services/apiClient';
import { useConsulta } from '../hooks/useConsulta';
import { usePantallaCompleta } from '../hooks/usePantallaCompleta';
import { useRegistroEnMapa } from '../hooks/useRegistroEnMapa';
import { useRutasEnvio } from '../hooks/useRutasEnvio';
import { mismaSeleccion, type Enfoque, type Seleccion } from '../hooks/useMapaOperacion';
import { MapaCiudad } from '../components/mapa/MapaCiudad';
import { PanelDetalle } from '../components/mapa/PanelDetalle';
import { RegistrarEnMapaModal, type TipoRegistro } from '../components/mapa/RegistrarEnMapaModal';
import { AvisoCaptura } from '../components/operacion/AvisoCaptura';
import { AvisosOperacion } from '../components/operacion/AvisosOperacion';
import { IndicadoresGlobales } from '../components/operacion/IndicadoresGlobales';
import { MenuOperacion } from '../components/operacion/MenuOperacion';
import { PanelIndicadores, type Criticidad } from '../components/operacion/PanelIndicadores';
import { PanelOperacion, type PestanaPanel } from '../components/operacion/PanelOperacion';
import { RelojesOperacion } from '../components/operacion/RelojesOperacion';
import { VentanaFiltros } from '../components/operacion/VentanaFiltros';
import { ListaAlmacenes } from '../components/panel/ListaAlmacenes';
import { ListaEnvios } from '../components/panel/ListaEnvios';
import { ListaVehiculos } from '../components/panel/ListaVehiculos';
import { Boton } from '../components/ui/Boton';
import { Modal } from '../components/ui/Modal';
import { Cargando, ErrorCarga } from '../components/ui/Avisos';
import { IconoDetener } from '../components/iconos';
import { esAlmacenVisible } from '../utilitarios/almacenes';
import { crearCanalReloj } from '../utilitarios/canalReloj';
import { corridaActiva, hayCorrida } from '../utilitarios/escenarios';
import { tipoDesdeCodigo } from '../utilitarios/vehiculos';

const SIN_VEHICULOS: VehiculoSnapshot[] = [];
const SIN_ALMACENES: AlmacenOperativo[] = [];
const SIN_PEDIDOS: PedidoOperativo[] = [];
const SIN_CRITICIDAD: Criticidad = { idSimulacion: null, relojSimulado: null, pedido: null };
/** Dimensiones del enunciado; se reemplazan por las de /api/mapa cuando responde. */
const CIUDAD_ENUNCIADO = { anchoKm: 70, altoKm: 50 };
const HORAS_ENTREGADOS_ALMACENES = 24;

/**
 * Operación: el mapa ocupa toda la ventana y lo demás flota encima. El menú
 * queda fuera de los datos para que se pueda salir aunque algo no cargue.
 */
export function EscenarioDashboard() {
  const { snapshot } = useSimulacion();
  const contenedor = useRef<HTMLDivElement | null>(null);
  return (
    <div ref={contenedor} className="relative flex min-h-0 flex-1 overflow-clip bg-bg text-texto motion-safe:animate-aparecer">
      <SemaforoProvider key={`${snapshot?.idSimulacion}-${snapshot?.escenario}`} escenario={snapshot?.escenario ?? null}>
        <Operacion contenedor={contenedor} />
      </SemaforoProvider>
      <div className="absolute left-3 top-3 z-40">
        <MenuOperacion />
      </div>
    </div>
  );
}

function Operacion({ contenedor }: { contenedor: RefObject<HTMLDivElement | null> }) {
  const rangos = useRangosSemaforo();
  const rangosAlmacenes = useRangosAlmacenes();
  const { snapshot, datosVigentes, recibidoEn, errorEstado, accionEnCurso, detener } = useSimulacion();
  const activa = corridaActiva(snapshot);
  const corrida = hayCorrida(snapshot);
  const idSimulacion = snapshot?.idSimulacion ?? null;

  // Cada vez que se entra a Operación el panel empieza cerrado.
  const [pestana, setPestana] = useState<PestanaPanel | null>(null);
  const [confirmarDetener, setConfirmarDetener] = useState(false);
  const pantalla = usePantallaCompleta(contenedor);
  const [canalReloj] = useState(crearCanalReloj);

  const [seleccion, setSeleccion] = useState<Seleccion>(null);
  const seleccionActual = useRef<Seleccion>(null);
  seleccionActual.current = seleccion;
  /** Lo último elegido en una lista: el mapa lo trae a la vista. */
  const [enfoque, setEnfoque] = useState<Enfoque | null>(null);
  /** Cuenta las selecciones hechas en el mapa: la lista va hasta esa fila. */
  const [seleccionDelMapa, setSeleccionDelMapa] = useState(0);

  /** Elegir lo que ya estaba seleccionado lo suelta. */
  const alternarSeleccion = useCallback((siguiente: Seleccion): Seleccion => {
    const resultado = mismaSeleccion(seleccionActual.current, siguiente) ? null : siguiente;
    setSeleccion(resultado);
    return resultado;
  }, []);
  const seleccionarEnMapa = useCallback((siguiente: Seleccion) => {
    const elegido = alternarSeleccion(siguiente);
    if (elegido?.tipo !== 'vehiculo' && elegido?.tipo !== 'almacen') return;
    // Con el panel cerrado basta el detalle sobre el mapa.
    setPestana((abierta) => abierta && (elegido.tipo === 'vehiculo' ? 'unidades' : 'almacenes'));
    setSeleccionDelMapa((n) => n + 1);
  }, [alternarSeleccion]);
  const seleccionarEnLista = useCallback((siguiente: Seleccion) => {
    const elegido = alternarSeleccion(siguiente);
    if (elegido?.tipo === 'vehiculo' || elegido?.tipo === 'almacen') setEnfoque({ tipo: elegido.tipo, id: elegido.id });
  }, [alternarSeleccion]);
  const seleccionarVehiculo = useCallback((id: string) => seleccionarEnLista({ tipo: 'vehiculo', id }), [seleccionarEnLista]);
  // Al elegir puntos el detalle taparía parte del mapa.
  const registro = useRegistroEnMapa(() => setSeleccion(null));

  const [pedidoResaltado, setPedidoResaltado] = useState<number | null>(null);
  const rutasDestacadas = useRutasEnvio(pedidoResaltado, idSimulacion, activa);

  useEffect(() => {
    setSeleccion(null);
    setPedidoResaltado(null);
  }, [idSimulacion]);

  // Esc cancela la selección y el resaltado del envío.
  useEffect(() => {
    const alTeclear = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      setSeleccion(null);
      setPedidoResaltado(null);
    };
    window.addEventListener('keydown', alTeclear);
    return () => window.removeEventListener('keydown', alTeclear);
  }, []);

  const controlFiltros = useFiltrosOperacion();
  const { filtros } = controlFiltros;
  const vehiculoVisible = useCallback((v: VehiculoSnapshot) => {
    const tipo = tipoDesdeCodigo(v.idVehiculo);
    return (!tipo || filtros.tiposVehiculo.includes(tipo))
      && filtros.semaforoVehiculos.includes(clasificarVehiculo(v, rangos));
  }, [filtros, rangos]);

  // Datos complementarios del backend.
  const mapa = useConsulta((s) => catalogoService.mapa(s), `mapa-${idSimulacion}`);
  const almacenes = useConsulta((s) => catalogoService.almacenes(s), `almacenes-${idSimulacion}-${snapshot?.estado}`, activa ? 15_000 : null);
  const flota = useConsulta((s) => catalogoService.vehiculos(s), `vehiculos-${idSimulacion}-${snapshot?.revisionOperativa ?? 0}`);
  const reloj = useRef<string | null>(null);
  reloj.current = snapshot?.relojSimulado ?? null;
  const bloqueos = useConsulta(
    (s) => catalogoService.bloqueos(reloj.current ? reloj.current.slice(0, 19) : null, s),
    `bloqueos-${idSimulacion}-${snapshot?.estado}-${snapshot?.bloqueosActivos}-${snapshot?.revisionOperativa ?? 0}`,
    activa ? 2_000 : null
  );
  const pedidos = useConsulta(
    (s) => (corrida ? catalogoService.pedidosVigentes(HORAS_ENTREGADOS_ALMACENES, s) : Promise.resolve(SIN_PEDIDOS)),
    `mapa-pedidos-${idSimulacion}-${snapshot?.estado}`,
    activa ? 8_000 : null
  );
  const criticidad = useConsulta(
    (s) => (corrida ? apiFetch<Criticidad>('/api/pedidos/criticidad', { autenticar: false, senal: s }) : Promise.resolve(SIN_CRITICIDAD)),
    `criticidad-${idSimulacion}-${snapshot?.estado}`,
    activa ? 8_000 : null
  );

  // El listado de pedidos se consulta periódicamente, pero la entrega se
  // confirma antes en el snapshot SSE. Al aumentar el contador, refrescar
  // inmediatamente para que el marcador del pedido no quede rezagado.
  const entregados = snapshot?.pedidos?.entregados;
  const ultimoConteo = useRef<{ idSimulacion: number | null; total: number } | null>(null);
  const recargarPedidos = pedidos.recargar;
  useEffect(() => {
    const anterior = ultimoConteo.current;
    ultimoConteo.current = entregados == null ? null : { idSimulacion, total: entregados };
    if (anterior && entregados != null && anterior.idSimulacion === idSimulacion && entregados > anterior.total) recargarPedidos();
  }, [idSimulacion, entregados, recargarPedidos]);

  const bloqueosActivos = useMemo(() => {
    if (!corrida || !snapshot?.relojSimulado) return [];
    const instante = snapshot.relojSimulado.slice(0, 19);
    return (bloqueos.datos ?? []).filter((b) =>
      b.estado !== 'CANCELADO' && b.inicio.slice(0, 19) <= instante && instante < b.fin.slice(0, 19)
    );
  }, [bloqueos.datos, corrida, snapshot?.relojSimulado]);

  const vehiculos = snapshot?.vehiculos ?? SIN_VEHICULOS;
  const vehiculosVisibles = useMemo(() => vehiculos.filter(vehiculoVisible), [vehiculos, vehiculoVisible]);
  const almacenesVisibles = useMemo(
    () => (almacenes.datos ?? SIN_ALMACENES).filter((a) => esAlmacenVisible(a, filtros.semaforoAlmacenes, rangosAlmacenes)),
    [almacenes.datos, filtros.semaforoAlmacenes, rangosAlmacenes]
  );
  // Si el filtro del mapa oculta lo seleccionado, el detalle se cierra con él.
  const visibles = useRef({ vehiculosVisibles, almacenesVisibles });
  visibles.current = { vehiculosVisibles, almacenesVisibles };
  useEffect(() => setSeleccion((actual) => {
    if (actual?.tipo === 'vehiculo') return visibles.current.vehiculosVisibles.some((v) => v.idVehiculo === actual.id) ? actual : null;
    if (actual?.tipo === 'almacen') return visibles.current.almacenesVisibles.some((a) => a.idAlmacen === actual.id) ? actual : null;
    return actual?.tipo === 'pedido' ? actual : null;
  }), [filtros]);

  const anchoKm = mapa.datos?.anchoKm ?? CIUDAD_ENUNCIADO.anchoKm;
  const altoKm = mapa.datos?.altoKm ?? CIUDAD_ENUNCIADO.altoKm;
  const dimensiones = useMemo(() => ({ anchoKm, altoKm }), [anchoKm, altoKm]);

  if (!snapshot) {
    return (
      <div className="flex flex-1 items-center justify-center p-6">
        {errorEstado ? (
          <ErrorCarga
            titulo="No se pudo obtener el estado de la simulación"
            error={`${errorEstado} El mapa se mostrará cuando se recupere la conexión.`}
            reintentar={() => window.location.reload()}
            className="w-full max-w-lg"
          />
        ) : (
          <Cargando texto="Conectando con SisRap…" />
        )}
      </div>
    );
  }

  const fechaReloj = snapshot.relojSimulado?.slice(0, 10) ?? null;
  const alRegistrarEnMapa = (tipo: TipoRegistro) => {
    (tipo === 'PEDIDO' ? pedidos : bloqueos).recargar();
    registro.limpiarPuntos();
  };

  return (
    <>
      <main
        className="@container relative min-w-0 flex-1 overflow-clip"
        // Las ventanas y los avisos del mapa dejan libre el ancho que ocupa el detalle.
        style={{ '--ancho-detalle': seleccion ? '364px' : '0px' } as CSSProperties}
        aria-label="Mapa de la operación"
      >
        <MapaCiudad
          dimensiones={dimensiones}
          almacenes={almacenesVisibles}
          vehiculos={vehiculosVisibles}
          vehiculoVisible={vehiculoVisible}
          corridaId={idSimulacion}
          pedidos={pedidos.datos ?? SIN_PEDIDOS}
          bloqueos={bloqueosActivos}
          seleccion={seleccion}
          alSeleccionar={seleccionarEnMapa}
          enfoque={enfoque}
          atenuado={corrida && !datosVigentes}
          animar={snapshot.estado === 'EJECUTANDO'}
          rutasDestacadas={rutasDestacadas}
          canalReloj={canalReloj}
          pantalla={pantalla}
          filtros={<VentanaFiltros {...controlFiltros} />}
          filtrosActivos={controlFiltros.activos}
          registro={registro}
        />

        <div className="absolute left-3 top-14 z-20 flex flex-col items-start gap-2">
          <RelojesOperacion snapshot={snapshot} canal={canalReloj} pedirDetener={() => setConfirmarDetener(true)} />
          {corrida && (
            <IndicadoresGlobales
              vehiculos={vehiculos}
              almacenes={almacenes.datos ?? SIN_ALMACENES}
              abrirIndicadores={() => setPestana('indicadores')}
            />
          )}
        </div>

        <AvisosOperacion
          snapshot={snapshot}
          datosVigentes={datosVigentes}
          recibidoEn={recibidoEn}
          errorMapa={mapa.error}
          errorBloqueos={bloqueos.error}
          pedidoResaltado={pedidoResaltado}
          conRuta={rutasDestacadas.length > 0}
          quitarResaltado={() => setPedidoResaltado(null)}
        >
          {registro.capturando && <AvisoCaptura registro={registro} />}
        </AvisosOperacion>

        {seleccion && (
          <PanelDetalle
            seleccion={seleccion}
            vehiculos={vehiculos}
            pedidos={pedidos.datos ?? SIN_PEDIDOS}
            catalogo={flota.datos}
            almacenes={almacenes.datos ?? SIN_ALMACENES}
            alSeleccionar={seleccionarEnMapa}
          />
        )}
      </main>

      <PanelOperacion pestana={pestana} alCambiar={setPestana}>
        {pestana === 'unidades' && (
          <ListaVehiculos
            vehiculos={vehiculosVisibles}
            fechaReloj={fechaReloj}
            reloj={snapshot.relojSimulado}
            idSeleccionado={seleccion?.tipo === 'vehiculo' ? seleccion.id : null}
            alSeleccionar={seleccionarVehiculo}
            seleccionDelMapa={seleccionDelMapa}
          />
        )}
        {pestana === 'almacenes' && (
          almacenes.datos ? (
            <ListaAlmacenes
              almacenes={almacenes.datos}
              pedidos={pedidos.datos ?? SIN_PEDIDOS}
              relojSimulado={snapshot.relojSimulado}
              seleccion={seleccion}
              alSeleccionar={seleccionarEnLista}
              seleccionDelMapa={seleccionDelMapa}
              niveles={filtros.semaforoAlmacenes}
              alternarNivel={(nivel) => controlFiltros.alternar('semaforoAlmacenes', nivel)}
            />
          ) : almacenes.error ? (
            <ErrorCarga titulo="No se pudieron leer los almacenes" error={almacenes.error} reintentar={almacenes.recargar} />
          ) : (
            <Cargando />
          )
        )}
        {pestana === 'envios' && (
          <ListaEnvios
            idSimulacion={idSimulacion}
            estadoCorrida={snapshot.estado}
            activa={activa}
            fechaReloj={fechaReloj}
            pedidoResaltado={pedidoResaltado}
            alResaltar={setPedidoResaltado}
          />
        )}
        {pestana === 'indicadores' && (
          <PanelIndicadores snapshot={snapshot} flota={flota} criticidad={criticidad} bloqueosCargados={bloqueos.datos != null} />
        )}
      </PanelOperacion>

      <RegistrarEnMapaModal
        key={registro.apertura}
        isOpen={registro.abierto}
        onClose={registro.cerrar}
        relojSimulado={snapshot.relojSimulado}
        finSimulacion={snapshot.fechaHoraFin}
        dimensiones={dimensiones}
        tipoInicial={registro.tipo}
        coordenadaPedido={registro.tipo === 'PEDIDO' ? registro.puntos[0] ?? null : null}
        verticesBloqueo={registro.puntos}
        alSolicitarCapturaPedido={registro.capturar}
        alSolicitarCapturaBloqueo={registro.capturar}
        alLimpiarCoordenadaPedido={registro.limpiarPuntos}
        alLimpiarVerticesBloqueo={registro.limpiarPuntos}
        alRegistrado={alRegistrarEnMapa}
      />

      <Modal isOpen={confirmarDetener} onClose={() => setConfirmarDetener(false)} titulo="Detener la corrida">
        <p className="text-sm text-texto">
          La corrida terminará para todos los dispositivos que la están viendo. Esta acción no se puede deshacer.
        </p>
        <div className="flex justify-end gap-2">
          <Boton variant="secundario" onClick={() => setConfirmarDetener(false)}>
            Cancelar
          </Boton>
          <Boton
            variant="peligro"
            icono={<IconoDetener tamano={17} />}
            disabled={accionEnCurso === 'DETENER'}
            disabledReason="Solicitud de detención en curso."
            onClick={async () => {
              await detener();
              setConfirmarDetener(false);
            }}
          >
            Detener corrida
          </Boton>
        </div>
      </Modal>
    </>
  );
}
