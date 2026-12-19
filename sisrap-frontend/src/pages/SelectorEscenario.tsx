import { RANGOS_INICIALES, rangosValidos, type RangosSemaforo } from '../estado/SemaforoVehiculos';
import { useEffect, useState, type ReactElement } from 'react';
import type { ConfiguracionOperativa, EscenarioSimulacion, CargaHistorica, TipoFlota } from '../types/api';
import { useSimulacion } from '../estado/SimulacionContext';
import { navegar } from '../estado/NavegacionApp';
import { apiFetch, textoError } from '../services/apiClient';
import { useConsulta } from '../hooks/useConsulta';
import { Boton } from '../components/ui/Boton';
import { Campo } from '../components/ui/Campo';
import { Panel } from '../components/ui/Panel';
import { Cargando, ErrorCarga } from '../components/ui/Avisos';
import { IconoCalendario, IconoColapso, IconoCorrecto, IconoIniciar, IconoReloj, IconoOjo } from '../components/iconos';
import { ESCENARIOS, ORDEN_ESCENARIOS, corridaActiva } from '../utilitarios/escenarios';
import { diaSimulado, formatoFecha, formatoHora, hoyLocal } from '../utilitarios/formato';
import { HistorialPedidos } from '../components/HistorialPedidos';
import { CalendariosCaso } from '../components/CalendariosCaso';

const ICONO_ESCENARIO: Record<EscenarioSimulacion, ReactElement> = {
  OPERACION_DIARIA: <IconoReloj tamano={24} />,
  SIMULACION_CINCO_DIAS: <IconoCalendario tamano={24} />,
  COLAPSO_LOGISTICO: <IconoColapso tamano={24} />,
};

const COLOR_ESCENARIO: Record<EscenarioSimulacion, string> = {
  OPERACION_DIARIA: 'text-mint bg-mint/10',
  SIMULACION_CINCO_DIAS: 'text-azul bg-azul/10',
  COLAPSO_LOGISTICO: 'text-rojo bg-rojo/10',
};

const ORDEN_FLOTA: TipoFlota[] = ['AUTO', 'MOTO', 'BICICLETA'];
const NOMBRES_FLOTA: Record<TipoFlota, string> = {
  AUTO: 'autos',
  MOTO: 'motos',
  BICICLETA: 'bicicletas',
};

type ParametrosAverias = {
  horasTipo1: number;
  horasDespuesFinTurnoTipo2: number;
  diasTipo3: number;
  horaRetornoTipo3: string;
  horasAntesTrasladoCentral: number;
  duracionTrasvaseHoras: number;
};

const PARAMETROS_AVERIAS_INICIALES: ParametrosAverias = {
  horasTipo1: 2,
  horasDespuesFinTurnoTipo2: 8,
  diasTipo3: 2,
  horaRetornoTipo3: '15:00',
  horasAntesTrasladoCentral: 4,
  duracionTrasvaseHoras: 0.5,
};

type PlantillaEscenario = ConfiguracionOperativa & {
  semaforoVehiculos?: RangosSemaforo;
  parametrosAverias?: ParametrosAverias;
  escenario: EscenarioSimulacion;
  anchoKm: number;
  altoKm: number;
};
type Ediciones = Record<string, string>;

const inputNumero = 'bg-bg border border-borde rounded text-texto font-mono text-xs text-center py-1 px-1 focus:outline-none focus:border-mint focus:ring-1 focus:ring-mint disabled:opacity-60';

function numero(valor: string): number {
  return valor.trim() === '' ? NaN : Number(valor);
}

function fechaHoraActualLocal(): { fecha: string; hora: string } {
  const ahora = new Date();
  const dos = (valor: number) => String(valor).padStart(2, '0');
  return {
    fecha: `${ahora.getFullYear()}-${dos(ahora.getMonth() + 1)}-${dos(ahora.getDate())}`,
    hora: `${dos(ahora.getHours())}:${dos(ahora.getMinutes())}`,
  };
}

function validarParametrosAverias(p: ParametrosAverias): string | null {
  if (!Number.isFinite(p.horasTipo1) || p.horasTipo1 < 0.1 || p.horasTipo1 > 720)
    return 'La duración de la avería tipo 1 debe estar entre 0.1 y 720 horas.';
  if (!Number.isFinite(p.horasDespuesFinTurnoTipo2) || p.horasDespuesFinTurnoTipo2 < 0 || p.horasDespuesFinTurnoTipo2 > 720)
    return 'Las horas posteriores al turno para la avería tipo 2 deben estar entre 0 y 720.';
  if (!Number.isInteger(p.diasTipo3) || p.diasTipo3 < 1 || p.diasTipo3 > 30)
    return 'La duración de la avería tipo 3 debe estar entre 1 y 30 días.';
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(p.horaRetornoTipo3))
    return 'La hora de retorno de la avería tipo 3 debe tener formato HH:mm.';
  if (!Number.isFinite(p.horasAntesTrasladoCentral) || p.horasAntesTrasladoCentral < 0 || p.horasAntesTrasladoCentral > 720)
    return 'La espera previa al traslado al almacén central debe estar entre 0 y 720 horas.';
  if (!Number.isFinite(p.duracionTrasvaseHoras) || p.duracionTrasvaseHoras < 0.05 || p.duracionTrasvaseHoras > 24)
    return 'La duración del trasvase debe estar entre 0.05 y 24 horas.';
  return null;
}

function validar(c: ConfiguracionOperativa, ancho?: number, alto?: number): string | null {
  if (c.almacenes.length !== 3 || c.flota.length !== 3) return 'Se requieren tres almacenes y tres tipos de vehículo.';
  if (c.almacenes.filter(a => a.tipo === 'CENTRAL').length !== 1) return 'Se requiere exactamente un almacén central.';
  const posiciones = new Set<string>();
  for (const a of c.almacenes) {
    const posicion = `${a.ubicacionX},${a.ubicacionY}`;
    if (posiciones.has(posicion)) return 'Los almacenes deben tener ubicaciones diferentes.';
    posiciones.add(posicion);
    if (!Number.isInteger(a.ubicacionX) || !Number.isInteger(a.ubicacionY) || a.ubicacionX < 0 || a.ubicacionY < 0 ||
      (ancho !== undefined && a.ubicacionX > ancho) || (alto !== undefined && a.ubicacionY > alto)) {
      return `Comprueba las coordenadas de ${a.nombre}.`;
    }
    if (a.tipo === 'CENTRAL' && a.capacidadMaxima !== null) return 'El almacén central debe tener inventario ilimitado.';
    if (a.tipo === 'INTERMEDIO' && (!Number.isInteger(a.capacidadMaxima) || (a.capacidadMaxima ?? 0) <= 0)) {
      return `La capacidad de ${a.nombre} debe ser un entero positivo.`;
    }
  }
  for (const f of c.flota) {
    if (!Number.isInteger(f.cantidad) || f.cantidad < 0 || f.cantidad > 200) return `Revisa la cantidad de ${NOMBRES_FLOTA[f.tipo]}.`;
    if (!Number.isInteger(f.capacidadPaquetes) || f.capacidadPaquetes <= 0) return `Revisa la capacidad de ${NOMBRES_FLOTA[f.tipo]}.`;
    if (!Number.isFinite(f.velocidadKmh) || f.velocidadKmh <= 0 || f.velocidadKmh > 999.99) return `Revisa la velocidad de ${NOMBRES_FLOTA[f.tipo]}.`;
    if (!Number.isFinite(f.costoPorKm) || f.costoPorKm < 0 || f.costoPorKm > 9999.99) return `Revisa el costo de ${NOMBRES_FLOTA[f.tipo]}.`;
  }
  if (c.flota.reduce((total, f) => total + f.cantidad, 0) === 0) return 'Debes configurar al menos un vehículo.';
  return null;
}

interface EntradaNumeroProps {
  etiqueta: string;
  valor: string;
  cambiar: (texto: string) => void;
  disabled: boolean;
  ancho?: string;
  minimo?: number;
  maximo?: number;
  paso?: number;
}

function EntradaNumero({ etiqueta, valor, cambiar, disabled, ancho = 'w-12', minimo = 0, maximo, paso = 1 }: EntradaNumeroProps) {
  return (
    <input
      type="number"
      aria-label={etiqueta}
      title={etiqueta}
      value={valor}
      onChange={e => cambiar(e.target.value)}
      onFocus={e => e.currentTarget.select()}
      min={minimo}
      max={maximo}
      step={paso}
      disabled={disabled}
      className={`${inputNumero} ${ancho}`}
    />
  );
}

export function SelectorEscenario({ datosDelCaso = false }: { datosDelCaso?: boolean }) {
  const { snapshot, sesion, iniciar, accionEnCurso, reintentarSesion } = useSimulacion();
  const [escenario, setEscenario] = useState<EscenarioSimulacion>('OPERACION_DIARIA');
  const [fechaInicio, setFechaInicio] = useState(hoyLocal());
  const [horaInicio, setHoraInicio] = useState('00:00');
  const [errorInicio, setErrorInicio] = useState<string | null>(null);
  const [errorGuardar, setErrorGuardar] = useState<string | null>(null);
  const [guardando, setGuardando] = useState(false);
  const [guardadas, setGuardadas] = useState<Partial<Record<EscenarioSimulacion, PlantillaEscenario>>>({});
  const [edicionesPorEscenario, setEdicionesPorEscenario] = useState<Partial<Record<EscenarioSimulacion, Ediciones>>>({});
  const [calendarioOcupado, setCalendarioOcupado] = useState(false);
  const [historicosOcupados, setHistoricosOcupados] = useState(false);
  const ediciones = edicionesPorEscenario[escenario] ?? {};
  const setEdiciones = (valor: Ediciones | ((prev: Ediciones) => Ediciones)) => {
    setEdicionesPorEscenario(prev => ({ ...prev,
      [escenario]: typeof valor === 'function' ? valor(prev[escenario] ?? {}) : valor,
    }));
  };
  const [mensajeGuardado, setMensajeGuardado] = useState(false);

  const consulta = useConsulta(s => apiFetch<PlantillaEscenario>(
    `/api/configuracion-operativa/escenarios/${escenario}`, { autenticar: false, senal: s }), `plantilla-${escenario}`);
  useEffect(() => {
    if (consulta.datos) {
      const recibida = consulta.datos;
      setGuardadas(prev => ({ ...prev, [recibida.escenario]: recibida }));
    }
  }, [consulta.datos]);
  const consultaHistoricos = useConsulta(async s => ({
    escenario,
    cargas: await apiFetch<CargaHistorica[]>(`/api/pedidos/cargas-historicas?escenario=${escenario}`,
      { autenticar: false, senal: s }),
  }), `historicos-${escenario}`);
  const historicosDelEscenario = consultaHistoricos.datos?.escenario === escenario;
  const historicos = {
    ...consultaHistoricos,
    datos: historicosDelEscenario ? consultaHistoricos.datos!.cargas : null,
    cargando: consultaHistoricos.cargando || !historicosDelEscenario,
  };

  const activa = corridaActiva(snapshot);
  const configuracionRecibida = guardadas[escenario] ?? (consulta.datos?.escenario === escenario ? consulta.datos : null);
  const configuracionIncompleta = configuracionRecibida !== null && (!Array.isArray(configuracionRecibida.almacenes) || !Array.isArray(configuracionRecibida.flota));
  const configuracionBackend = configuracionIncompleta ? null : configuracionRecibida;
  const base = configuracionBackend;
  const editables = Boolean(configuracionBackend) && !activa && !guardando && !calendarioOcupado && !historicosOcupados && !accionEnCurso && !consulta.cargando && !consulta.error;
  const pendientes = Object.keys(ediciones).length > 0;

  const leer = (clave: string, valor: number) => ediciones[clave] ?? String(valor);
  const cambiar = (clave: string, valor: string) => {
    setEdiciones(prev => ({ ...prev, [clave]: valor }));
    setMensajeGuardado(false);
    setErrorGuardar(null);
  };
  const anchoKm = numero(leer('mapa.ancho', configuracionBackend?.anchoKm ?? 70));
  const altoKm = numero(leer('mapa.alto', configuracionBackend?.altoKm ?? 50));
  const dimensionesValidas = Number.isInteger(anchoKm) && Number.isInteger(altoKm)
    && anchoKm >= 1 && anchoKm <= 150 && altoKm >= 1 && altoKm <= 150;
  const rangos = {
    amarilloDesdePct: numero(leer('semaforo.amarillo', base?.semaforoVehiculos?.amarilloDesdePct ?? RANGOS_INICIALES.amarilloDesdePct)),
    rojoDesdePct: numero(leer('semaforo.rojo', base?.semaforoVehiculos?.rojoDesdePct ?? RANGOS_INICIALES.rojoDesdePct)),
  };
  const averiasBase = base?.parametrosAverias ?? PARAMETROS_AVERIAS_INICIALES;
  const parametrosAverias: ParametrosAverias = {
    horasTipo1: numero(leer('averias.tipo1.horas', averiasBase.horasTipo1)),
    horasDespuesFinTurnoTipo2: numero(leer('averias.tipo2.horas', averiasBase.horasDespuesFinTurnoTipo2)),
    diasTipo3: numero(leer('averias.tipo3.dias', averiasBase.diasTipo3)),
    horaRetornoTipo3: ediciones['averias.tipo3.hora'] ?? averiasBase.horaRetornoTipo3,
    horasAntesTrasladoCentral: numero(leer('averias.traslado.espera', averiasBase.horasAntesTrasladoCentral)),
    duracionTrasvaseHoras: numero(leer('averias.traslado.duracion', averiasBase.duracionTrasvaseHoras)),
  };
  const borrador: PlantillaEscenario | null = configuracionBackend ? {
    escenario, anchoKm, altoKm, semaforoVehiculos: rangos, parametrosAverias,
    almacenes: configuracionBackend.almacenes.map(a => ({
      ...a,
      ubicacionX: numero(leer(`a.${a.idAlmacen}.x`, a.ubicacionX)),
      ubicacionY: numero(leer(`a.${a.idAlmacen}.y`, a.ubicacionY)),
      capacidadMaxima: a.tipo === 'CENTRAL' ? null : numero(leer(`a.${a.idAlmacen}.stock`, a.capacidadMaxima ?? 0)),
    })),
    flota: configuracionBackend.flota.map(f => ({
      ...f,
      cantidad: numero(leer(`f.${f.tipo}.cantidad`, f.cantidad)),
      capacidadPaquetes: numero(leer(`f.${f.tipo}.capacidad`, f.capacidadPaquetes)),
      velocidadKmh: numero(leer(`f.${f.tipo}.velocidad`, f.velocidadKmh)),
      costoPorKm: numero(leer(`f.${f.tipo}.costo`, f.costoPorKm)),
    })),
  } : null;
  const errorValidacion = !dimensionesValidas ? 'El ancho y alto deben ser enteros entre 1 y 150 km.'
    : !rangosValidos(rangos) ? 'Semáforo: introduce porcentajes enteros con 1 ≤ amarillo < rojo ≤ 100.'
    : validarParametrosAverias(parametrosAverias) ?? (borrador ? validar(borrador, anchoKm, altoKm) : null);

  async function guardar() {
    if (!borrador || !pendientes || errorValidacion || !editables) return;
    setGuardando(true);
    setErrorGuardar(null);
    setMensajeGuardado(false);
    try {
      const respuesta = await apiFetch<PlantillaEscenario>(`/api/configuracion-operativa/escenarios/${escenario}`,
        { metodo: 'PUT', cuerpo: borrador });
      setGuardadas(prev => ({ ...prev, [escenario]: respuesta }));
      setEdiciones({});
      setMensajeGuardado(true);
    } catch (e) {
      setErrorGuardar(textoError(e));
    } finally {
      setGuardando(false);
    }
  }

  const fechaValida = /^\d{4}-\d{2}-\d{2}$/.test(fechaInicio);
  const horaValida = /^([01]\d|2[0-3]):[0-5]\d$/.test(horaInicio);
  const requiereFechaHoraManual = escenario !== 'OPERACION_DIARIA';
  const motivoBloqueo =
    sesion.fase === 'CARGANDO' ? 'Preparando la sesión.' :
    sesion.fase === 'ERROR' ? 'No hay una sesión disponible para iniciar.' :
    accionEnCurso === 'INICIAR' ? 'Solicitud de inicio en curso.' :
    activa ? 'Existe otra corrida en curso.' :
    guardando || calendarioOcupado || historicosOcupados ? 'Guardando los parámetros del escenario.' :
    !configuracionBackend || consulta.cargando ? 'Cargando la configuración del escenario.' :
    consulta.error ? 'No se pudo verificar la configuración del escenario.' :
    pendientes ? 'Guarda los cambios de parámetros, averías, mapa, almacenes y flota antes de iniciar.' :
    errorValidacion ??
    (requiereFechaHoraManual && !fechaValida ? 'Indica una fecha de inicio válida.' :
    requiereFechaHoraManual && !horaValida ? 'Indica una hora de inicio válida.' : undefined);

  async function alIniciar() {
    if (motivoBloqueo) { setErrorInicio(motivoBloqueo); return; }
    setErrorInicio(null);
    const semilla = crypto.getRandomValues(new Uint32Array(1))[0] & 0x7fffffff;
    // En operaciones cotidianas el usuario no selecciona fecha ni hora:
    // se toma el instante actual al pulsar Iniciar. El servidor también lo
    // vuelve a determinar para mantener una única referencia temporal.
    const inicio = escenario === 'OPERACION_DIARIA'
      ? fechaHoraActualLocal()
      : { fecha: fechaInicio, hora: horaInicio };
    const resultado = await iniciar(escenario, inicio.fecha, semilla, inicio.hora);
    if (resultado.ok || resultado.corridaEnCurso) navegar({ nombre: 'operacion' });
    else setErrorInicio(resultado.mensaje);
  }

  return (
    <div className="flex-1 overflow-y-auto">
      <div className="max-w-6xl mx-auto w-full px-4 sm:px-8 py-6 space-y-6">
        <div>
          <h1 className="text-2xl font-semibold text-texto">{datosDelCaso ? 'Parámetros del escenario' : 'Seleccione el escenario de operación'}</h1>
          <p className="text-sm text-texto2 mt-1 max-w-3xl leading-relaxed">
            {datosDelCaso
              ? (escenario === 'OPERACION_DIARIA'
                ? 'Configura la operación. Los pedidos históricos son opcionales y puedes dejar esta sección vacía.'
                : 'Configura el escenario antes de iniciar. Los pedidos históricos son opcionales.')
              : 'Selecciona el modo de trabajo.'}
          </p>
        </div>

        {activa && snapshot?.escenario && (
          <div className="flex flex-wrap items-center gap-3 border border-azul/60 bg-azul/10 rounded-lg px-4 py-3">
            <span className="text-azul"><IconoOjo tamano={20} /></span>
            <div className="text-sm flex-1 min-w-[240px]">
              <p className="text-texto font-semibold">Hay una corrida en curso: {ESCENARIOS[snapshot.escenario].titulo}</p>
              <p className="text-texto2">
                {snapshot.escenario === 'OPERACION_DIARIA'
                  ? 'La operación permanece activa. Consulta la hora real y el tiempo transcurrido en la vista de operación.'
                  : <>Día {diaSimulado(snapshot.fechaHoraInicio, snapshot.relojSimulado) ?? '—'} ·{' '}
                    <span className="font-mono">{formatoHora(snapshot.relojSimulado)}</span> ·{' '}
                    <span className="font-mono">{formatoFecha(snapshot.relojSimulado)}</span>.</>}
                {' '}No se puede iniciar otra hasta que termine o la detenga su controlador.
              </p>
            </div>
            <Boton variant="secundario" onClick={() => navegar({ nombre: 'operacion' })}>Ver la corrida</Boton>
          </div>
        )}

        {sesion.fase === 'ERROR' && <ErrorCarga titulo="No se pudo preparar la sesión" error={sesion.error} reintentar={reintentarSesion} />}
        {configuracionIncompleta && <ErrorCarga titulo="Configuración operativa incompleta" error="El backend no devolvió las listas de almacenes y flota requeridas. Comprueba la configuración del escenario." reintentar={consulta.recargar} />}

        <section>
          <h2 className="text-xs uppercase tracking-wider text-texto2 font-semibold border-b border-borde pb-1.5 mb-3">Escenario</h2>
          <div className="grid grid-cols-1 md:grid-cols-3 gap-4" role="radiogroup" aria-label="Escenario">
            {ORDEN_ESCENARIOS.map(id => {
              const e = ESCENARIOS[id];
              const elegido = escenario === id;
              return (
                <button key={id} role="radio" aria-checked={elegido} disabled={guardando || calendarioOcupado || historicosOcupados || !!accionEnCurso}
                  onClick={() => { setEscenario(id); setMensajeGuardado(false); setErrorGuardar(null); setErrorInicio(null); }}
                  className={`text-left p-5 rounded-xl border transition-colors flex flex-col gap-2 ${
                    elegido ? 'bg-panel2 border-mint ring-1 ring-mint' : 'bg-panel border-borde hover:border-texto2'
                  }`}>
                  <div className="flex items-start justify-between">
                    <span className={`p-2 rounded ${COLOR_ESCENARIO[id]}`}>{ICONO_ESCENARIO[id]}</span>
                    {elegido && <span className="text-mint flex items-center gap-1 text-xs"><IconoCorrecto tamano={18} /> Elegido</span>}
                  </div>
                  <h3 className="text-base font-semibold text-texto">{e.titulo}</h3>
                  <p className="text-sm text-texto2 leading-relaxed flex-1">{e.resumen}</p>
                  <div className="border-t border-borde pt-2 text-sm text-texto2">
                    <span className="text-texto font-semibold">Condición de término: </span>{e.condicionTermino}
                  </div>
                </button>
              );
            })}
          </div>
        </section>

        <section className="space-y-4">
          {!datosDelCaso && <Panel className="w-full [&_label]:text-sm [&_h3]:text-base [&_h3]:normal-case [&_h3]:tracking-normal [&_p]:text-sm"
            titulo={escenario === 'OPERACION_DIARIA' ? 'Operación día a día' : 'Inicio de la simulación'}
            subtitulo={escenario === 'OPERACION_DIARIA' ? 'La hora real se tomará automáticamente al comenzar.' : 'Fecha y hora desde las que se ejecutará el escenario.'}>
            {escenario === 'OPERACION_DIARIA' ? (
              <div className="flex flex-col sm:flex-row sm:items-center sm:justify-between gap-4">
                <p className="text-sm text-texto2">La operación comenzará inmediatamente.</p>
                <Boton variant="primario" icono={<IconoIniciar tamano={18} />} onClick={alIniciar}
                  disabled={activa || !!accionEnCurso || guardando || calendarioOcupado || historicosOcupados}
                  disabledReason={activa ? 'Hay una operación en curso.' : 'Espera a que termine la operación actual.'}
                  className="min-h-11 px-6 py-2.5 text-base w-full sm:w-auto">
                  {accionEnCurso === 'INICIAR' ? 'Iniciando…' : 'Iniciar operaciones'}
                </Boton>
              </div>
            ) : (
              <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-[1fr_1fr_auto] items-end gap-4">
                <Campo label="Fecha de inicio" type="date" value={fechaInicio} className="min-h-11 text-base"
                  onChange={e => { setFechaInicio(e.target.value); setErrorInicio(null); }} disabled={activa || !!accionEnCurso} required />
                <Campo label="Hora de inicio" type="time" value={horaInicio} step={60} className="min-h-11 text-base"
                  onChange={e => { setHoraInicio(e.target.value); setErrorInicio(null); }} disabled={activa || !!accionEnCurso} required />
                <Boton variant="primario" icono={<IconoIniciar tamano={18} />} onClick={alIniciar}
                  disabled={activa || !!accionEnCurso || guardando || calendarioOcupado || historicosOcupados}
                  disabledReason={activa ? 'Hay una simulación en curso.' : 'Espera a que termine la operación actual.'}
                  className="min-h-11 px-6 py-2.5 text-base w-full sm:col-span-2 lg:col-span-1">
                  {accionEnCurso === 'INICIAR' ? 'Iniciando…' : 'Iniciar simulación'}
                </Boton>
              </div>
            )}
            {errorInicio && <div role="alert" className="mt-4 rounded-md border border-ambar/50 bg-ambar/10 p-4 text-sm">
              <p className="font-semibold text-texto">No se puede iniciar el escenario</p>
              <p className="mt-1 text-texto">{errorInicio}</p>
              <button className="mt-3 min-h-11 rounded-md border border-borde bg-panel px-4 py-2 font-medium text-texto hover:border-mint focus-visible:outline-2 focus-visible:outline-mint"
                onClick={() => { setErrorInicio(null); navegar({ nombre: 'datos' }); }}>
                Revisar parámetros del escenario
              </button>
            </div>}
          </Panel>}

          <div hidden={!datosDelCaso}>
          <Panel key={escenario} titulo="Parámetros del escenario" subtitulo={`Configuración de ${ESCENARIOS[escenario].titulo.toLowerCase()}.`}>
            <div className="space-y-4 text-xs">
              <section className="rounded-lg border border-borde bg-panel p-4 space-y-3 text-sm">
                <h4 className="font-semibold text-texto">Semáforo de carga de vehículos</h4>
                <p className="text-texto2">Porcentaje de la capacidad ocupada. Estos rangos se guardan solo para el escenario seleccionado.</p>
                <div className="flex flex-wrap gap-5">
                  <label className="flex items-center gap-2">Amarillo desde (%)
                    <EntradaNumero etiqueta="Porcentaje de inicio del amarillo" valor={leer('semaforo.amarillo', base?.semaforoVehiculos?.amarilloDesdePct ?? 50)} cambiar={v => cambiar('semaforo.amarillo', v)} disabled={!editables} minimo={1} maximo={99} ancho="w-20" />
                  </label>
                  <label className="flex items-center gap-2">Rojo desde (%)
                    <EntradaNumero etiqueta="Porcentaje de inicio del rojo" valor={leer('semaforo.rojo', base?.semaforoVehiculos?.rojoDesdePct ?? 80)} cambiar={v => cambiar('semaforo.rojo', v)} disabled={!editables} minimo={2} maximo={100} ancho="w-20" />
                  </label>
                </div>
                {rangosValidos(rangos) && <div className="grid grid-cols-2 lg:grid-cols-4 gap-2">
                  <p className="rounded bg-bg p-2 text-texto2">Vacío: 0 paquetes</p>
                  <p className="rounded bg-bg p-2 text-mint">Verde: más de 0 y menos de {rangos.amarilloDesdePct}%</p>
                  <p className="rounded bg-bg p-2 text-ambar">Amarillo: desde {rangos.amarilloDesdePct}% hasta menos de {rangos.rojoDesdePct}%</p>
                  <p className="rounded bg-bg p-2 text-rojo">Rojo: {rangos.rojoDesdePct}% o más</p>
                </div>}
              </section>
              <section className="rounded-lg border border-borde bg-panel p-4 space-y-3 text-sm">
                <div>
                  <h4 className="font-semibold text-texto">Parámetros de averías</h4>
                  <p className="text-xs text-texto2 mt-1">Define la indisponibilidad y el tratamiento de cada tipo. Los valores se guardan de manera independiente para el escenario seleccionado.</p>
                </div>
                <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
                  <div className="rounded-md border border-borde bg-bg p-3 space-y-2">
                    <h5 className="font-semibold text-amber-500">Tipo 1 - Leve</h5>
                    <label className="block text-xs text-texto2">Tiempo de inoperatividad (horas)
                      <EntradaNumero etiqueta="Tiempo de inoperatividad de la avería tipo 1 en horas" valor={leer('averias.tipo1.horas', averiasBase.horasTipo1)} cambiar={v => cambiar('averias.tipo1.horas', v)} disabled={!editables} minimo={0.1} maximo={720} paso={0.1} ancho="w-24" />
                    </label>
                    <p className="text-[11px] text-texto2">La unidad permanece en el punto de avería hasta su retorno.</p>
                  </div>
                  <div className="rounded-md border border-borde bg-bg p-3 space-y-2">
                    <h5 className="font-semibold text-orange-500">Tipo 2 - Moderada</h5>
                    <label className="block text-xs text-texto2">Horas después del fin del turno
                      <EntradaNumero etiqueta="Horas adicionales después de finalizar el turno para la avería tipo 2" valor={leer('averias.tipo2.horas', averiasBase.horasDespuesFinTurnoTipo2)} cambiar={v => cambiar('averias.tipo2.horas', v)} disabled={!editables} minimo={0} maximo={720} paso={0.5} ancho="w-24" />
                    </label>
                    <p className="text-[11px] text-texto2">Se calcula desde el fin del turno en curso.</p>
                  </div>
                  <div className="rounded-md border border-borde bg-bg p-3 space-y-2">
                    <h5 className="font-semibold text-rose-600">Tipo 3 - Grave</h5>
                    <label className="block text-xs text-texto2">Días de inoperatividad
                      <EntradaNumero etiqueta="Días de inoperatividad de la avería tipo 3" valor={leer('averias.tipo3.dias', averiasBase.diasTipo3)} cambiar={v => cambiar('averias.tipo3.dias', v)} disabled={!editables} minimo={1} maximo={30} ancho="w-20" />
                    </label>
                    <label className="block text-xs text-texto2">Hora de retorno
                      <input type="time" aria-label="Hora de retorno de la avería tipo 3" value={ediciones['averias.tipo3.hora'] ?? averiasBase.horaRetornoTipo3} onChange={e => cambiar('averias.tipo3.hora', e.target.value)} disabled={!editables} className={`${inputNumero} w-28`} />
                    </label>
                  </div>
                </div>
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 pt-1">
                  <label className="flex flex-wrap items-center gap-2 text-xs text-texto2">Espera para trasladar la carga al almacén central (horas)
                    <EntradaNumero etiqueta="Horas antes de trasladar la carga averiada al almacén central" valor={leer('averias.traslado.espera', averiasBase.horasAntesTrasladoCentral)} cambiar={v => cambiar('averias.traslado.espera', v)} disabled={!editables} minimo={0} maximo={720} paso={0.5} ancho="w-20" />
                  </label>
                  <label className="flex flex-wrap items-center gap-2 text-xs text-texto2">Duración del trasvase (horas)
                    <EntradaNumero etiqueta="Duración del trasvase de carga en horas" valor={leer('averias.traslado.duracion', averiasBase.duracionTrasvaseHoras)} cambiar={v => cambiar('averias.traslado.duracion', v)} disabled={!editables} minimo={0.05} maximo={24} paso={0.05} ancho="w-20" />
                  </label>
                </div>
              </section>
              <div className="rounded-lg border border-borde bg-panel p-3 space-y-3">
                <h4 className="text-sm font-semibold text-texto">Mapa de la ciudad</h4>
                <div className="flex flex-wrap items-center gap-4">
                  <label className="flex items-center gap-2 text-texto2">Ancho (km)
                    <EntradaNumero etiqueta="Ancho del mapa en kilómetros" valor={leer('mapa.ancho', base?.anchoKm ?? 70)}
                      cambiar={v => cambiar('mapa.ancho', v)} disabled={!editables} minimo={1} maximo={150} ancho="w-20" />
                  </label>
                  <label className="flex items-center gap-2 text-texto2">Alto (km)
                    <EntradaNumero etiqueta="Alto del mapa en kilómetros" valor={leer('mapa.alto', base?.altoKm ?? 50)}
                      cambiar={v => cambiar('mapa.alto', v)} disabled={!editables} minimo={1} maximo={150} ancho="w-20" />
                  </label>
                </div>
                {borrador && dimensionesValidas && <svg viewBox={`-5 -5 ${anchoKm + 10} ${altoKm + 10}`}
                  role="img" aria-label="Vista previa de las dimensiones y almacenes" className="h-40 w-full rounded bg-bg">
                  <defs><pattern id="reticula-configuracion" width="5" height="5" patternUnits="userSpaceOnUse">
                    <path d="M 5 0 L 0 0 0 5" fill="none" stroke="currentColor" strokeWidth="0.15" className="text-borde" />
                  </pattern></defs>
                  <rect width={anchoKm} height={altoKm} fill="url(#reticula-configuracion)" stroke="currentColor" strokeWidth="0.3" className="text-texto2" />
                  {borrador.almacenes.filter(a => Number.isFinite(a.ubicacionX) && Number.isFinite(a.ubicacionY)).map(a =>
                    <circle key={a.idAlmacen} cx={a.ubicacionX} cy={altoKm - a.ubicacionY} r="1.3"
                      fill="currentColor" className={a.tipo === 'CENTRAL' ? 'text-mint' : 'text-azul'}>
                      <title>{a.nombre}: ({a.ubicacionX}, {a.ubicacionY})</title>
                    </circle>)}
                </svg>}
                <p className="text-texto2">Coordenadas enteras: X de 0 a {dimensionesValidas ? anchoKm : 'ancho'} e Y de 0 a {dimensionesValidas ? altoKm : 'alto'}.
                  Los almacenes, destinos históricos y bloqueos deben quedar dentro del mapa.</p>
              </div>
              <div>
                <p className="text-texto2 mb-1">Almacenes</p>
                {!base ? <Cargando /> : (
                  <ul className="space-y-1">
                    {base.almacenes.map(a => (
                      <li key={a.idAlmacen} className="flex items-center justify-between flex-wrap gap-x-2 gap-y-1 bg-panel border border-borde rounded px-2 py-1">
                        <span className="text-texto">{a.nombre} <span className="text-texto2">({a.tipo === 'CENTRAL' ? 'central' : 'intermedio'})</span></span>
                        <div className="flex items-center flex-wrap gap-1 font-mono text-texto2">
                          <span>(</span>
                          <EntradaNumero etiqueta={`Coordenada X de ${a.nombre}`} valor={leer(`a.${a.idAlmacen}.x`, a.ubicacionX)}
                            cambiar={v => cambiar(`a.${a.idAlmacen}.x`, v)} disabled={!editables} maximo={dimensionesValidas ? anchoKm : undefined} />
                          <span>,</span>
                          <EntradaNumero etiqueta={`Coordenada Y de ${a.nombre}`} valor={leer(`a.${a.idAlmacen}.y`, a.ubicacionY)}
                            cambiar={v => cambiar(`a.${a.idAlmacen}.y`, v)} disabled={!editables} maximo={dimensionesValidas ? altoKm : undefined} />
                          <span>)</span>
                          {a.tipo === 'INTERMEDIO' && <>
                            <span className="ml-2">stock</span>
                            <EntradaNumero etiqueta={`Capacidad de ${a.nombre} en paquetes`} valor={leer(`a.${a.idAlmacen}.stock`, a.capacidadMaxima ?? 0)}
                              cambiar={v => cambiar(`a.${a.idAlmacen}.stock`, v)} disabled={!editables} minimo={1} ancho="w-16" />
                          </>}
                        </div>
                      </li>
                    ))}
                  </ul>
                )}
              </div>
              <div>
                <p className="text-texto2 mb-1">Flota</p>
                {!base ? <Cargando /> : (
                  <ul className="space-y-1">
                    {ORDEN_FLOTA.map(tipo => {
                      const f = base.flota.find(x => x.tipo === tipo);
                      if (!f) return null;
                      return (
                        <li key={tipo} className="flex items-center justify-between flex-wrap gap-x-2 gap-y-1 bg-panel border border-borde rounded px-2 py-1">
                          <div className="flex gap-1 items-center text-texto">
                            <EntradaNumero etiqueta={`Cantidad de ${NOMBRES_FLOTA[tipo]}`} valor={leer(`f.${tipo}.cantidad`, f.cantidad)}
                              cambiar={v => cambiar(`f.${tipo}.cantidad`, v)} disabled={!editables} maximo={200} />
                            <strong>{NOMBRES_FLOTA[tipo]}</strong>
                          </div>
                          <div className="flex items-center flex-wrap gap-1 font-mono text-texto2">
                            <EntradaNumero etiqueta={`Capacidad de ${NOMBRES_FLOTA[tipo]} en paquetes`} valor={leer(`f.${tipo}.capacidad`, f.capacidadPaquetes)}
                              cambiar={v => cambiar(`f.${tipo}.capacidad`, v)} disabled={!editables} minimo={1} />
                            <span>paq ·</span>
                            <EntradaNumero etiqueta={`Velocidad de ${NOMBRES_FLOTA[tipo]} en km/h`} valor={leer(`f.${tipo}.velocidad`, f.velocidadKmh)}
                              cambiar={v => cambiar(`f.${tipo}.velocidad`, v)} disabled={!editables} minimo={0.01} paso={0.01} ancho="w-16" />
                            <span>km/h · S/</span>
                            <EntradaNumero etiqueta={`Costo por kilómetro de ${NOMBRES_FLOTA[tipo]}`} valor={leer(`f.${tipo}.costo`, f.costoPorKm)}
                              cambiar={v => cambiar(`f.${tipo}.costo`, v)} disabled={!editables} paso={0.01} ancho="w-16" />
                            <span>/km</span>
                          </div>
                        </li>
                      );
                    })}
                  </ul>
                )}
              </div>
              <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
                <span className={`text-xs ${pendientes ? 'text-ambar' : 'text-texto2'}`}>
                  {pendientes ? 'Cambios sin guardar' : mensajeGuardado ? 'Cambios guardados' : 'Guardado para este escenario'}
                </span>
                <div className="flex flex-wrap gap-2">
                <Boton variant="secundario" disabled={!pendientes || !editables}
                  onClick={() => { setEdiciones({}); setErrorGuardar(null); setMensajeGuardado(false); }}>Descartar</Boton>
                <Boton variant="secundario" disabled={!pendientes || !editables || !!errorValidacion}
                  disabledReason={errorValidacion ?? undefined} onClick={guardar}>
                  {guardando ? 'Guardando…' : 'Guardar cambios'}
                </Boton>
                </div>
              </div>
              {errorValidacion && <p className="text-xs text-rojo" role="alert">{errorValidacion}</p>}
              {errorGuardar && <ErrorCarga titulo="No se pudo guardar" error={errorGuardar} />}
              {consulta.error &&
                <ErrorCarga titulo="No se pudo consultar la configuración" error={consulta.error} reintentar={consulta.recargar} />}
              <CalendariosCaso bloqueado={activa || guardando || historicosOcupados || pendientes || !configuracionBackend || !!accionEnCurso}
                alOcupado={setCalendarioOcupado} fechaInicio={fechaInicio} horaInicio={horaInicio} escenario={escenario} />
              <p className="text-xs text-texto2">Cada escenario conserva sus propios parámetros del escenario. Los cambios sin guardar se conservan al cambiar de escenario.</p>
              <HistorialPedidos escenario={escenario} consulta={historicos} alOcupado={setHistoricosOcupados}
                bloqueado={activa || guardando || calendarioOcupado || pendientes || !configuracionBackend || consulta.cargando || !!consulta.error || !!accionEnCurso} />
              <p className="text-xs text-texto2">La carga y eliminación de históricos se aplica únicamente al escenario seleccionado. En Operaciones día a día puedes dejar esta sección vacía; en ese caso no se generarán pedidos automáticos y podrás registrar los envíos durante la operación.</p>
            </div>
          </Panel>
          </div>
        </section>
      </div>
    </div>
  );
}
