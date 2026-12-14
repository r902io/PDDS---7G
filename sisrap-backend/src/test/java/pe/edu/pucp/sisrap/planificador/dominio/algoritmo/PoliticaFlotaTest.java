package pe.edu.pucp.sisrap.planificador.dominio.algoritmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.parametros.dominio.Configuracion;
import pe.edu.pucp.sisrap.parametros.dominio.MargenSeguridad;
import pe.edu.pucp.sisrap.parametros.dominio.ParametrosAlgoritmo;
import pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;
import pe.edu.pucp.sisrap.planificador.dominio.objetivo.FuncionObjetivo;

/**
 * Reparto de los pedidos entre autos, motos y bicicletas: la opción más barata solo se usa
 * si deja el margen de seguridad; si no alcanza, la que llega antes.
 */
class PoliticaFlotaTest {

    /** Nadie está en su refrigerio: los turnos empiezan a las 07:00, 15:00 y 23:00. */
    private static final LocalDateTime AHORA = LocalDateTime.of(2026, 10, 1, 14, 30);
    private static final Nodo CENTRAL = new Nodo(25, 15);

    @Test
    void unPedidoChicoYCercanoConPlazoHolgadoVaEnBicicleta() {
        assertEquals("TB", tipoElegido(pedido(1, 3, TipoPrioridad.REGULAR_36H, 36, 30, 18)));
    }

    @Test
    void seisPaquetesVanEnMoto() {
        assertEquals("TM", tipoElegido(pedido(1, 6, TipoPrioridad.REGULAR_36H, 36, 30, 18)));
    }

    @Test
    void masDeOchoPaquetesVanEnAuto() {
        assertEquals("TA", tipoElegido(pedido(1, 9, TipoPrioridad.REGULAR_36H, 36, 30, 18)));
    }

    @Test
    void unPedidoUrgenteYLejanoVaEnLaOpcionRapida() {
        // 44 km en 4 h, con 1 h de atención: la moto deja 1 h 14 min y la bicicleta
        // llega tarde. Con 52 km la moto solo deja 55 min: se usa el auto.
        assertEquals("TM", tipoElegido(pedido(1, 2, TipoPrioridad.PRIORIZADO_4H, 4, 55, 29)));
        assertEquals("TA", tipoElegido(pedido(1, 2, TipoPrioridad.PRIORIZADO_4H, 4, 60, 32)));
    }

    @Test
    void siNingunaDejaElMargenSeEligeLaQueLlegaAntes() {
        // Quedan 2 h para 15 km y 1 h de atención: la moto deja 24 min y el auto, 37.
        Ruta ruta = unica(planificar(reglas(MargenSeguridad.predeterminado()), new Pedido(1L, "c1", 2,
                TipoPrioridad.PRIORIZADO_4H, new Nodo(35, 20), AHORA.minusHours(2), 4)));
        assertEquals("TA", tipo(ruta));
        assertTrue(ValidadorSla.deficitMargen(ruta) > 0);
        assertTrue(ValidadorSla.cumplePlazos(ruta));
    }

    @Test
    void elMargenEvitaLaBicicletaQueLlegaJusto() {
        // 54 km en bicicleta son 4 h 30 min de viaje, 1 h de refrigerio y 1 h de atención: cabe en
        // 8 h, pero deja 1 h 30 min y el margen pide 2 h.
        Pedido justo = pedido(1, 2, TipoPrioridad.PRIORIZADO_8H, 8, 55, 39);
        assertEquals("TB", tipo(unica(planificar(reglas(MargenSeguridad.NINGUNO), justo))));
        assertEquals("TM", tipoElegido(justo));
    }

    @Test
    void nuncaLlegaTardePorElegirLoMasBarato() {
        List<Pedido> pedidos = new ArrayList<>();
        int[][] casos = {{2, 36, 60, 45}, {4, 18, 5, 40}, {3, 12, 50, 5}, {7, 8, 45, 40}, {1, 4, 40, 30},
                {12, 4, 10, 10}, {20, 12, 69, 2}, {4, 8, 1, 1}, {2, 4, 55, 20}, {5, 36, 2, 48}};
        for (int[] c : casos) {
            pedidos.add(pedido(pedidos.size() + 1, c[0], prioridad(c[1]), c[1], c[2], c[3]));
        }
        Solucion solucion = planificar(reglas(MargenSeguridad.predeterminado()), pedidos.toArray(Pedido[]::new));
        assertEquals(0, solucion.getPedidosTardios());
        assertTrue(solucion.getPedidosNoAsignados().isEmpty());
        for (Ruta ruta : solucion.getRutas()) assertTrue(ValidadorSla.cumplePlazos(ruta));
        assertEquals(Set.of("TA", "TM", "TB"), Set.copyOf(solucion.getRutas().stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty()).map(PoliticaFlotaTest::tipo).toList()));
    }

    @Test
    void elConstructorVorazSigueLaMismaPolitica() {
        for (int[] caso : new int[][] {{3, 36, 30, 18, 2}, {6, 36, 30, 18, 1}, {9, 36, 30, 18, 0}, {2, 4, 60, 32, 0}}) {
            Pedido pedido = pedido(1, caso[0], prioridad(caso[1]), caso[1], caso[2], caso[3]);
            List<Ruta> rutas = ConstructorVoraz.crearRutasVacias(
                    contexto(reglas(MargenSeguridad.predeterminado()), pedido));
            List<Pedido> sinAsignar = new ArrayList<>();
            ConstructorVoraz.insertarPedidos(rutas, List.of(pedido), sinAsignar, true);
            assertTrue(sinAsignar.isEmpty());
            Ruta usada = rutas.stream().filter(r -> !r.getSecuenciaPedidos().isEmpty()).findFirst().orElseThrow();
            assertEquals(List.of("TA", "TM", "TB").get(caso[4]), tipo(usada), caso[0] + " paquetes");
        }
    }

    @Test
    void elMargenEsElMayorEntreElMinimoYLaParteDelPlazo() {
        MargenSeguridad margen = MargenSeguridad.predeterminado();
        assertEquals(1.0, margen.exigidoPara(4));
        assertEquals(2.0, margen.exigidoPara(8));
        assertEquals(9.0, margen.exigidoPara(36));
    }

    // ------------------------------------------------------------------

    private static String tipoElegido(Pedido pedido) {
        return tipo(unica(planificar(reglas(MargenSeguridad.predeterminado()), pedido)));
    }

    private static String tipo(Ruta ruta) {
        return ruta.getVehiculo().getIdVehiculo().substring(0, 2);
    }

    private static Ruta unica(Solucion solucion) {
        List<Ruta> usadas = solucion.getRutas().stream().filter(r -> !r.getSecuenciaPedidos().isEmpty()).toList();
        assertEquals(1, usadas.size());
        return usadas.get(0);
    }

    private static TipoPrioridad prioridad(int horas) {
        return horas == 36 ? TipoPrioridad.REGULAR_36H : TipoPrioridad.valueOf("PRIORIZADO_" + horas + "H");
    }

    private static Pedido pedido(long id, int cantidad, TipoPrioridad prioridad, int horas, int x, int y) {
        return new Pedido(id, "c" + id, cantidad, prioridad, new Nodo(x, y), AHORA, horas);
    }

    private static ReglasPlanificacion reglas(MargenSeguridad margen) {
        return new ReglasPlanificacion(1, 1, true, true, 70, 50).conMargen(margen);
    }

    /** Cuatro unidades de cada tipo en el central, con los datos del caso. */
    private static ContextoPlanificacion contexto(ReglasPlanificacion reglas, Pedido... pedidos) {
        List<Vehiculo> flota = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            flota.add(new Vehiculo("TA0" + i, 24, 40, 8, CENTRAL));
            flota.add(new Vehiculo("TM0" + i, 8, 25, 6, CENTRAL));
            flota.add(new Vehiculo("TB0" + i, 4, 12, 3, CENTRAL));
        }
        return new ContextoPlanificacion(List.of(pedidos), flota,
                List.of(new Almacen("ALM-CENTRAL", CENTRAL, null, null)), AHORA, reglas, Set.of(), true);
    }

    private static Solucion planificar(ReglasPlanificacion reglas, Pedido... pedidos) {
        ContextoPlanificacion contexto = contexto(reglas, pedidos);
        return new AlgoritmoGenetico(new ParametrosAlgoritmo(configuracion(), 7L),
                new FuncionObjetivo(configuracion(), contexto), 400L).planificar(contexto);
    }

    private static Configuracion configuracion() {
        Map<String, String> v = new HashMap<>();
        v.put("ga.poblacion", "12"); v.put("ga.generaciones", "10"); v.put("ga.cruzamiento", "0.9");
        v.put("ga.mutacion", "0.01"); v.put("ga.elitismo", "1"); v.put("ga.torneo", "2");
        v.put("ga.proporcionVoraz", "0.5"); v.put("sa.temperaturaInicial", "1000"); v.put("sa.temperaturaFinal", "1");
        v.put("sa.enfriamiento", "0.95"); v.put("sa.iteraciones", "40"); v.put("sa.recalentamiento", "0.3");
        v.put("sa.calibrar", "true"); v.put("sa.aceptacion", "0.6"); v.put("sa.muestras", "100");
        v.put("sa.maxNiveles", "1000"); v.put("busqueda.movimientos", "DOS_OPT,SWAP,RELOCATE,CROSS_ROUTE,VEHICLE_CHANGE");
        v.put("objetivo.beta1", "100"); v.put("objetivo.beta2", "1000"); v.put("objetivo.beta3", "10000");
        v.put("operacion.servicioHoras", "1"); v.put("operacion.servicioDentroPlazo", "true");
        v.put("operacion.distanciaNodoKm", "1"); v.put("operacion.incluirRetorno", "true");
        return new Configuracion(v);
    }
}
