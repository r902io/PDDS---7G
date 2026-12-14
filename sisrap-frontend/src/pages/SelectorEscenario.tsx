import { COLOR_SEMAFORO, describirNivel, ORDEN_NIVELES, RANGOS_INICIALES, rangosValidos, type Medida, type RangosSemaforo } from '../utilitarios/semaforo';
import { useEffect, useState, type ReactElement, type ReactNode } from 'react';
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
import { diaSimulado, formatoDecimal, formatoEntero, formatoFecha, formatoHora, hoyLocal } from '../utilitarios/formato';
import { PARAMETROS_AVERIAS_INICIALES, reglaAveria, type ParametrosAverias } from '../utilitarios/averias';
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

type PlantillaEscenario = ConfiguracionOperativa & {
  semaforoVehiculos?: RangosSemaforo;
  semaforoAlmacenes?: RangosSemaforo;
  parametrosAverias?: ParametrosAverias;
  margenSeguridad?: MargenSeguridad;
  escenario: EscenarioSimulacion;
  anchoKm: number;
  altoKm: number;
};
type Ediciones = Record<string, string>;

/** Holgura que debe quedar antes del plazo para elegir una unidad por su costo. */
interface MargenSeguridad {
  margenMinimoHoras: number;
  /** Entre 0 y 0.9; en pantalla se edita como porcentaje. */
  fraccionPlazo: number;
}
const MARGEN_INICIAL: MargenSeguridad = { margenMinimoHoras: 1, fraccionPlazo: 0.25 };

function validarMargen({ margenMinimoHoras, fraccionPlazo }: MargenSeguridad): string | null {
  if (!Number.isFinite(margenMinimoHoras) || margenMinimoHoras < 0 || margenMinimoHoras > 24)
    return 'El margen mínimo de la política de flota debe estar entre 0 y 24 horas.';
  if (!Number.isFinite(fraccionPlazo) || fraccionPlazo < 0 || fraccionPlazo > 0.9)
    return 'El margen de la política de flota debe estar entre 0 y 90 % del plazo.';
  return null;
}

const porcentajeDe = (fraccion: number) => Math.round(fraccion * 10_000) / 100;

const margenPara = (m: MargenSeguridad, plazoHoras: number) =>
  formatoDecimal(Math.max(m.margenMinimoHoras, m.fraccionPlazo * plazoHoras));

const inputNumero = 'bg-bg border border-borde rounded text-texto font-mono text-xs text-center py-1 px-1 focus:outline-none focus:border-mint focus:ring-1 focus:ring-mint disabled:opacity-60';

function numero(valor: string): number {
  return valor.trim() === '' ? NaN : Number(valor);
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
  for (const [numero, espera] of [[2, p.horasAntesTrasladoTipo2], [3, p.horasAntesTrasladoTipo3]])
    if (!Number.isFinite(espera) || espera < 0 || espera > 720)
      return `El tiempo en el lugar de la avería tipo ${numero} debe estar entre 0 y 720 horas.`;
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

/** Los dos porcentajes que separan los niveles, con la lectura que tendrán en Operación. */
function SemaforoEditable({ titulo, medida, clave, rangos, ediciones, cambiar, disabled }: {
  titulo: string;
  medida: Medida;
  clave: string;
  rangos: RangosSemaforo;
  ediciones: Ediciones;
  cambiar: (clave: string, valor: string) => void;
  disabled: boolean;
}) {
  const campo = (nombre: 'amarillo' | 'rojo', valor: number, minimo: number, maximo: number) => (
    <label className="flex items-center gap-2">{nombre === 'amarillo' ? 'Amarillo' : 'Rojo'} desde (%)
      <EntradaNumero etiqueta={`${titulo}: porcentaje de inicio del ${nombre}`} valor={ediciones[`${clave}.${nombre}`] ?? String(valor)}
        cambiar={v => cambiar(`${clave}.${nombre}`, v)} disabled={disabled} minimo={minimo} maximo={maximo} ancho="w-20" />
    </label>
  );
  return (
    <section className="rounded-lg border border-borde bg-panel p-4 space-y-3 text-sm">
      <h4 className="font-semibold text-texto">{titulo}</h4>
      <div className="flex flex-wrap gap-5">
        {campo('amarillo', rangos.amarilloDesdePct, 1, 99)}
        {campo('rojo', rangos.rojoDesdePct, 2, 100)}
      </div>
      {rangosValidos(rangos) && (
        <ul className="grid grid-cols-1 gap-1 text-xs sm:grid-cols-2">
          {ORDEN_NIVELES.map(nivel => <li key={nivel} style={{ color: COLOR_SEMAFORO[nivel] }}>{describirNivel(medida, nivel, rangos)}</li>)}
        </ul>
      )}
    </section>
  );
}

function Plegable({ titulo, children }: { titulo: string; children: ReactNode }) {
  return (
    <details className="rounded-lg border border-borde bg-panel px-4 py-3 text-sm text-texto2">
      <summary className="cursor-pointer font-medium text-texto">{titulo}</summary>
      <div className="mt-2 leading-relaxed">{children}</div>
    </details>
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
  const leerRangos = (clave: string, guardados: RangosSemaforo | undefined): RangosSemaforo => ({
    amarilloDesdePct: numero(leer(`${clave}.amarillo`, (guardados ?? RANGOS_INICIALES).amarilloDesdePct)),
    rojoDesdePct: numero(leer(`${clave}.rojo`, (guardados ?? RANGOS_INICIALES).rojoDesdePct)),
  });
  const semaforoVehiculos = leerRangos('semaforo', base?.semaforoVehiculos);
  const semaforoAlmacenes = leerRangos('semaforoAlmacenes', base?.semaforoAlmacenes);
  const averiasBase = base?.parametrosAverias ?? PARAMETROS_AVERIAS_INICIALES;
  const parametrosAverias: ParametrosAverias = {
    horasTipo1: numero(leer('averias.tipo1.horas', averiasBase.horasTipo1)),
    horasDespuesFinTurnoTipo2: numero(leer('averias.tipo2.horas', averiasBase.horasDespuesFinTurnoTipo2)),
    diasTipo3: numero(leer('averias.tipo3.dias', averiasBase.diasTipo3)),
    horaRetornoTipo3: ediciones['averias.tipo3.hora'] ?? averiasBase.horaRetornoTipo3,
    horasAntesTrasladoCentral: averiasBase.horasAntesTrasladoCentral,
    horasAntesTrasladoTipo2: numero(leer('averias.tipo2.espera', averiasBase.horasAntesTrasladoTipo2)),
    horasAntesTrasladoTipo3: numero(leer('averias.tipo3.espera', averiasBase.horasAntesTrasladoTipo3)),
    duracionTrasvaseHoras: numero(leer('averias.traslado.duracion', averiasBase.duracionTrasvaseHoras)),
  };
  const margenBase = base?.margenSeguridad ?? MARGEN_INICIAL;
  const margenSeguridad: MargenSeguridad = {
    margenMinimoHoras: numero(leer('margen.horas', margenBase.margenMinimoHoras)),
    // Se redondea para que 25 % se guarde como 0.25 y no como 0.25000000000000006.
    fraccionPlazo: Math.round(numero(leer('margen.porcentaje', porcentajeDe(margenBase.fraccionPlazo))) * 100) / 10_000,
  };
  const borrador: PlantillaEscenario | null = configuracionBackend ? {
    escenario, anchoKm, altoKm, semaforoVehiculos, semaforoAlmacenes, parametrosAverias, margenSeguridad,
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
    : !rangosValidos(semaforoVehiculos) ? 'Semáforo de unidades: introduce porcentajes enteros con 1 ≤ amarillo < rojo ≤ 100.'
    : !rangosValidos(semaforoAlmacenes) ? 'Semáforo de almacenes: introduce porcentajes enteros con 1 ≤ amarillo < rojo ≤ 100.'
    : validarParametrosAverias(parametrosAverias) ?? validarMargen(margenSeguridad) ?? (borrador ? validar(borrador, anchoKm, altoKm) : null);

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
  const { desdeMedianoche } = ESCENARIOS[escenario];
  const horaElegida = desdeMedianoche ? '00:00' : horaInicio;
  const horaValida = /^([01]\d|2[0-3]):[0-5]\d$/.test(horaElegida);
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
    (historicos.error ? 'No se pudo verificar la carga histórica del escenario.' :
    historicos.cargando || !historicos.datos ? 'Consultando los históricos del escenario.' :
    !historicos.datos.some(carga => carga.filas > 0) ? 'Este escenario no tiene pedidos cargados. Carga al menos un archivo de pedidos en Parámetros del escenario antes de iniciar.' :
    !fechaValida ? 'Indica una fecha de inicio válida.' :
    !horaValida ? 'Indica una hora de inicio válida.' : undefined);

  async function alIniciar() {
    if (motivoBloqueo) { setErrorInicio(motivoBloqueo); return; }
    setErrorInicio(null);
    const semilla = crypto.getRandomValues(new Uint32Array(1))[0] & 0x7fffffff;
    const resultado = await iniciar(escenario, fechaInicio, semilla, horaElegida);
    if (resultado.ok || resultado.corridaEnCurso) navegar({ nombre: 'operacion' });
    else setErrorInicio(resultado.mensaje);
  }

  return (
    <div className="flex-1 overflow-y-auto">
      <div className="max-w-6xl mx-auto w-full px-4 sm:px-8 py-6 space-y-6">
        <div>
          <h1 className="text-2xl font-semibold text-texto">{datosDelCaso ? 'Parámetros del escenario' : 'Iniciar una simulación'}</h1>
          <p className="text-sm text-texto2 mt-1 max-w-3xl leading-relaxed">
            {datosDelCaso
              ? 'Configura cada escenario y carga sus pedidos antes de iniciar una simulación.'
              : 'Elige el escenario, la fecha y la hora desde las que se simula la operación.'}
          </p>
        </div>

        {activa && snapshot?.escenario && (
          <div className="flex flex-wrap items-center gap-3 border border-azul/60 bg-azul/10 rounded-lg px-4 py-3">
            <span className="text-azul"><IconoOjo tamano={20} /></span>
            <div className="text-sm flex-1 min-w-[240px]">
              <p className="text-texto font-semibold">Hay una corrida en curso: {ESCENARIOS[snapshot.escenario].titulo}</p>
              <p className="text-texto2">
                Día {diaSimulado(snapshot.fechaHoraInicio, snapshot.relojSimulado) ?? '—'} ·{' '}
                <span className="font-mono">{formatoHora(snapshot.relojSimulado)}</span> ·{' '}
                <span className="font-mono">{formatoFecha(snapshot.relojSimulado)}</span>.
                No se puede iniciar otra hasta que termine o la detenga su controlador.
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
                  className={`flex items-center gap-3 rounded-xl border px-4 py-3 text-left transition-colors ${
                    elegido ? 'bg-panel2 border-mint ring-1 ring-mint' : 'bg-panel border-borde hover:border-texto2'
                  }`}>
                  <span className={`shrink-0 p-2 rounded ${COLOR_ESCENARIO[id]}`}>{ICONO_ESCENARIO[id]}</span>
                  <span className="min-w-0 flex-1 font-semibold text-texto">{e.titulo}</span>
                  {elegido && <span className="shrink-0 text-mint"><IconoCorrecto tamano={18} /><span className="sr-only">Elegido</span></span>}
                </button>
              );
            })}
          </div>
        </section>

        <section className="space-y-4">
          {!datosDelCaso && <Panel className="w-full [&_label]:text-sm">
            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-[1fr_1fr_auto] items-end gap-4">
              <Campo label="Fecha de inicio" type="date" value={fechaInicio} className="min-h-11 text-base"
                onChange={e => { setFechaInicio(e.target.value); setErrorInicio(null); }} disabled={activa || !!accionEnCurso} required />
              <Campo label="Hora de inicio" type="time" value={horaElegida} step={60} className="min-h-11 text-base"
                onChange={e => { setHoraInicio(e.target.value); setErrorInicio(null); }} disabled={desdeMedianoche || activa || !!accionEnCurso} required />
              <Boton variant="primario" icono={<IconoIniciar tamano={18} />} onClick={alIniciar}
                disabled={activa || !!accionEnCurso || guardando || calendarioOcupado || historicosOcupados}
                disabledReason={activa ? 'Hay una simulación en curso.' : 'Espera a que termine la operación actual.'}
                className="min-h-11 px-6 py-2.5 text-base w-full sm:col-span-2 lg:col-span-1">
                {accionEnCurso === 'INICIAR' ? 'Iniciando…' : 'Iniciar simulación'}
              </Boton>
            </div>
            <p className="mt-3 text-xs text-texto2">
              La simulación de cinco días y la del colapso empiezan siempre a las 00:00, para simular días completos.
            </p>
            {errorInicio && <div role="alert" className="mt-4 rounded-md border border-ambar/50 bg-ambar/10 p-4 text-sm">
              <p className="font-semibold text-texto">No se puede iniciar la simulación</p>
              <p className="mt-1 text-texto">{errorInicio}</p>
              <button className="mt-3 min-h-11 rounded-md border border-borde bg-panel px-4 py-2 font-medium text-texto hover:border-mint focus-visible:outline-2 focus-visible:outline-mint"
                onClick={() => { setErrorInicio(null); navegar({ nombre: 'datos' }); }}>
                Revisar parámetros del escenario
              </button>
            </div>}
          </Panel>}

          {!datosDelCaso && <>
            <Plegable titulo="Sobre este escenario">
              <p>{ESCENARIOS[escenario].resumen}</p>
              <p className="mt-1"><span className="font-semibold text-texto">Condición de término: </span>{ESCENARIOS[escenario].condicionTermino}</p>
            </Plegable>
            <Plegable titulo="Configuración que se usará">
              {!base ? <p>Cargando la configuración…</p> : (
                <dl className="grid gap-x-4 gap-y-1 sm:grid-cols-[auto_1fr]">
                  <dt className="font-semibold text-texto">Flota</dt>
                  <dd>{ORDEN_FLOTA.map(t => `${base.flota.find(f => f.tipo === t)?.cantidad ?? 0} ${NOMBRES_FLOTA[t]}`).join(', ')}</dd>
                  <dt className="font-semibold text-texto">Almacenes</dt>
                  <dd>{base.almacenes.map(a => `${a.nombre} (${a.ubicacionX}, ${a.ubicacionY})`).join(', ')}</dd>
                  <dt className="font-semibold text-texto">Política de flota</dt>
                  <dd>Margen de {formatoDecimal(margenBase.margenMinimoHoras)} h o {porcentajeDe(margenBase.fraccionPlazo)} % del plazo, el mayor</dd>
                  <dt className="font-semibold text-texto">Pedidos cargados</dt>
                  <dd>{historicos.datos ? formatoEntero(historicos.datos.reduce((n, carga) => n + carga.filas, 0)) : 'Consultando…'}</dd>
                </dl>
              )}
              <button type="button" className="mt-2 text-azul underline" onClick={() => navegar({ nombre: 'datos' })}>Cambiar en Parámetros del escenario</button>
            </Plegable>
          </>}

          <div hidden={!datosDelCaso}>
          <Panel key={escenario} titulo="Parámetros del escenario" subtitulo={`Configuración de ${ESCENARIOS[escenario].titulo.toLowerCase()}.`}>
            <div className="space-y-4 text-xs">
              <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
                <SemaforoEditable titulo="Semáforo de carga de unidades" medida="unidades" clave="semaforo" rangos={semaforoVehiculos}
                  ediciones={ediciones} cambiar={cambiar} disabled={!editables} />
                <SemaforoEditable titulo="Semáforo de ocupación de almacenes" medida="almacenes" clave="semaforoAlmacenes" rangos={semaforoAlmacenes}
                  ediciones={ediciones} cambiar={cambiar} disabled={!editables} />
              </div>
              <section className="rounded-lg border border-borde bg-panel p-4 space-y-3 text-sm">
                <div>
                  <h4 className="font-semibold text-texto">Parámetros de averías</h4>
                  <p className="text-xs text-texto2 mt-1">Define la indisponibilidad y el tratamiento de cada tipo. Los valores se guardan de manera independiente para el escenario seleccionado.</p>
                </div>
                <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
                  <div className="rounded-md border border-borde bg-bg p-3 space-y-2">
                    <h5 className="font-semibold text-amber-500">Tipo 1 - Leve</h5>
                    <label className="flex items-center justify-between gap-2 text-xs text-texto2">En el lugar (horas)
                      <EntradaNumero etiqueta="Horas en el lugar de la avería tipo 1" valor={leer('averias.tipo1.horas', averiasBase.horasTipo1)} cambiar={v => cambiar('averias.tipo1.horas', v)} disabled={!editables} minimo={0.1} maximo={720} paso={0.1} ancho="w-24" />
                    </label>
                    <p className="text-[11px] leading-snug text-texto2">{reglaAveria('TIPO1_MENOR', parametrosAverias)}</p>
                  </div>
                  <div className="rounded-md border border-borde bg-bg p-3 space-y-2">
                    <h5 className="font-semibold text-orange-500">Tipo 2 - Moderada</h5>
                    <label className="flex items-center justify-between gap-2 text-xs text-texto2">En el lugar (horas)
                      <EntradaNumero etiqueta="Horas en el lugar de la avería tipo 2 antes de pasar al taller" valor={leer('averias.tipo2.espera', averiasBase.horasAntesTrasladoTipo2)} cambiar={v => cambiar('averias.tipo2.espera', v)} disabled={!editables} minimo={0} maximo={720} paso={0.5} ancho="w-24" />
                    </label>
                    <label className="flex items-center justify-between gap-2 text-xs text-texto2">Retorno después del fin del turno (horas)
                      <EntradaNumero etiqueta="Horas después del fin del turno en que retorna la avería tipo 2" valor={leer('averias.tipo2.horas', averiasBase.horasDespuesFinTurnoTipo2)} cambiar={v => cambiar('averias.tipo2.horas', v)} disabled={!editables} minimo={0} maximo={720} paso={0.5} ancho="w-24" />
                    </label>
                    <p className="text-[11px] leading-snug text-texto2">{reglaAveria('TIPO2_INTERMEDIA', parametrosAverias)}</p>
                  </div>
                  <div className="rounded-md border border-borde bg-bg p-3 space-y-2">
                    <h5 className="font-semibold text-rose-600">Tipo 3 - Grave</h5>
                    <label className="flex items-center justify-between gap-2 text-xs text-texto2">En el lugar (horas)
                      <EntradaNumero etiqueta="Horas en el lugar de la avería tipo 3 antes de pasar al taller" valor={leer('averias.tipo3.espera', averiasBase.horasAntesTrasladoTipo3)} cambiar={v => cambiar('averias.tipo3.espera', v)} disabled={!editables} minimo={0} maximo={720} paso={0.5} ancho="w-24" />
                    </label>
                    <label className="flex items-center justify-between gap-2 text-xs text-texto2">Días hasta el retorno
                      <EntradaNumero etiqueta="Días hasta el retorno de la avería tipo 3" valor={leer('averias.tipo3.dias', averiasBase.diasTipo3)} cambiar={v => cambiar('averias.tipo3.dias', v)} disabled={!editables} minimo={1} maximo={30} ancho="w-24" />
                    </label>
                    <label className="flex items-center justify-between gap-2 text-xs text-texto2">Hora de retorno
                      <input type="time" aria-label="Hora de retorno de la avería tipo 3" value={parametrosAverias.horaRetornoTipo3} onChange={e => cambiar('averias.tipo3.hora', e.target.value)} disabled={!editables} className={`${inputNumero} w-28`} />
                    </label>
                    <p className="text-[11px] leading-snug text-texto2">{reglaAveria('TIPO3_MAYOR', parametrosAverias)}</p>
                  </div>
                </div>
                <div className="pt-1">
                  <label className="flex flex-wrap items-center gap-2 text-xs text-texto2">Duración del trasvase de paquetes a otra unidad (horas)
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
              <section className="rounded-lg border border-borde bg-panel p-4 space-y-3 text-sm">
                <div>
                  <h4 className="font-semibold text-texto">Política de flota</h4>
                  <p className="text-xs text-texto2 mt-1 leading-relaxed">
                    Cada pedido va en la unidad más barata que llega con este margen antes de su plazo. Si ninguna lo deja, va en
                    la que llega antes. Un margen mayor usa más autos y motos; uno menor, más bicicletas.
                  </p>
                </div>
                <div className="flex flex-wrap gap-x-6 gap-y-2 text-xs text-texto2">
                  <label className="flex items-center gap-2">Margen mínimo (horas)
                    <EntradaNumero etiqueta="Margen mínimo antes del plazo, en horas" valor={leer('margen.horas', margenBase.margenMinimoHoras)}
                      cambiar={v => cambiar('margen.horas', v)} disabled={!editables} minimo={0} maximo={24} paso={0.25} ancho="w-20" />
                  </label>
                  <label className="flex items-center gap-2">Parte del plazo (%)
                    <EntradaNumero etiqueta="Margen como porcentaje del plazo del pedido" valor={leer('margen.porcentaje', porcentajeDe(margenBase.fraccionPlazo))}
                      cambiar={v => cambiar('margen.porcentaje', v)} disabled={!editables} minimo={0} maximo={90} paso={5} ancho="w-20" />
                  </label>
                </div>
                {!validarMargen(margenSeguridad) && (
                  <p className="text-[11px] leading-snug text-texto2">
                    Se exige el mayor de los dos: {margenPara(margenSeguridad, 4)} h para un plazo de 4 h, {margenPara(margenSeguridad, 12)} h
                    para 12 h y {margenPara(margenSeguridad, 36)} h para 36 h.
                  </p>
                )}
              </section>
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
              <p className="text-xs text-texto2">La carga y eliminación de históricos se aplica únicamente al escenario seleccionado.</p>
            </div>
          </Panel>
          </div>
        </section>
      </div>
    </div>
  );
}
