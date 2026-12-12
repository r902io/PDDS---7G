package pe.edu.pucp.sisrap.configuracionoperativa.infraestructura;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.Plantilla;
import pe.edu.pucp.sisrap.flota.dominio.TipoAveria;

/** Cuándo vuelve y cuándo se traslada una unidad averiada, con las reglas del caso y con otras. */
class ParametrosAveriasTest {

    private static final ParametrosAverias CASO = ParametrosAverias.predeterminados();

    private static LocalDateTime dia(int dia, int hora, int minuto) {
        return LocalDateTime.of(2026, 10, dia, hora, minuto);
    }

    @Test
    void retornoConLasReglasDelCaso() {
        // Tipo 1: dos horas en el lugar.
        assertEquals(dia(1, 9, 20), CASO.retorno(TipoAveria.TIPO1_MENOR, dia(1, 7, 20)));
        // Tipo 2: un turno completo de taller después del turno en que ocurre.
        assertEquals(dia(1, 23, 0), CASO.retorno(TipoAveria.TIPO2_INTERMEDIA, dia(1, 7, 20)));
        assertEquals(dia(2, 7, 0), CASO.retorno(TipoAveria.TIPO2_INTERMEDIA, dia(1, 22, 59)));
        assertEquals(dia(2, 15, 0), CASO.retorno(TipoAveria.TIPO2_INTERMEDIA, dia(2, 0, 30)));
        // Tipo 3: dos días y vuelve a las 15:00.
        assertEquals(dia(3, 15, 0), CASO.retorno(TipoAveria.TIPO3_MAYOR, dia(1, 7, 20)));
        assertEquals(dia(3, 15, 0), CASO.retorno(TipoAveria.TIPO3_MAYOR, dia(1, 15, 0)));
        assertEquals(dia(4, 15, 0), CASO.retorno(TipoAveria.TIPO3_MAYOR, dia(1, 15, 1)));
    }

    @Test
    void trasladoConLasReglasDelCaso() {
        assertEquals(Optional.empty(), CASO.traslado(TipoAveria.TIPO1_MENOR, dia(1, 7, 20)));
        assertEquals(Optional.of(dia(1, 11, 20)), CASO.traslado(TipoAveria.TIPO2_INTERMEDIA, dia(1, 7, 20)));
        assertEquals(Optional.of(dia(1, 11, 20)), CASO.traslado(TipoAveria.TIPO3_MAYOR, dia(1, 7, 20)));
    }

    @Test
    void retornoYTrasladoConParametrosCambiados() {
        ParametrosAverias otros = new ParametrosAverias(1.5, 4, 1, "09:30", 4, 0.5, 2.0, 6.0);
        otros.validar();

        assertEquals(dia(1, 8, 50), otros.retorno(TipoAveria.TIPO1_MENOR, dia(1, 7, 20)));
        assertEquals(dia(1, 19, 0), otros.retorno(TipoAveria.TIPO2_INTERMEDIA, dia(1, 7, 20)));
        assertEquals(dia(2, 9, 30), otros.retorno(TipoAveria.TIPO3_MAYOR, dia(1, 7, 20)));
        assertEquals(dia(3, 9, 30), otros.retorno(TipoAveria.TIPO3_MAYOR, dia(1, 10, 0)));
        assertEquals(Optional.of(dia(1, 9, 20)), otros.traslado(TipoAveria.TIPO2_INTERMEDIA, dia(1, 7, 20)));
        assertEquals(Optional.of(dia(1, 13, 20)), otros.traslado(TipoAveria.TIPO3_MAYOR, dia(1, 7, 20)));
    }

    /** Así quedaron guardadas las plantillas antes de separar la espera por tipo. */
    @Test
    void plantillaGuardadaSinLosCamposNuevosUsaElValorCompartido() {
        Plantilla leida = leer("""
                {"escenario":"OPERACION_DIARIA","anchoKm":70,"altoKm":50,"almacenes":[],"flota":[],
                 "semaforoVehiculos":{"amarilloDesdePct":40,"rojoDesdePct":70},
                 "parametrosAverias":{"horasTipo1":3.0,"horasDespuesFinTurnoTipo2":8.0,"diasTipo3":2,
                   "horaRetornoTipo3":"15:00","horasAntesTrasladoCentral":5.0,"duracionTrasvaseHoras":0.5}}
                """);
        ParametrosAverias p = leida.parametrosAverias();

        p.validar();
        assertEquals(3.0, p.horasTipo1());
        assertEquals(5.0, p.horasAntesTrasladoTipo2());
        assertEquals(5.0, p.horasAntesTrasladoTipo3());
    }

    @Test
    void plantillaSinParametrosDeAveriasTomaLosValoresDelCaso() {
        Plantilla leida = leer("""
                {"escenario":"OPERACION_DIARIA","anchoKm":70,"altoKm":50,"almacenes":[],"flota":[]}
                """);

        assertEquals(CASO, leida.parametrosAverias());
        assertEquals(4.0, leida.parametrosAverias().horasAntesTrasladoTipo2());
        assertEquals(4.0, leida.parametrosAverias().horasAntesTrasladoTipo3());
    }

    @Test
    void guardarYLeerConservaLaEsperaDeCadaTipo() {
        JsonMapper json = JsonMapper.builder().build();
        ParametrosAverias original = new ParametrosAverias(2, 8, 2, "15:00", 4, 0.5, 1.0, 6.0);

        assertEquals(original, json.readValue(json.writeValueAsString(original), ParametrosAverias.class));
    }

    @Test
    void rechazaValoresFueraDeRango() {
        assertThrows(IllegalArgumentException.class,
                () -> new ParametrosAverias(2, 8, 2, "15:00", 4, 0.5, -1.0, 4.0).validar());
        assertThrows(IllegalArgumentException.class,
                () -> new ParametrosAverias(2, 8, 2, "15:00", 4, 0.5, 4.0, Double.NaN).validar());
        assertThrows(IllegalArgumentException.class,
                () -> new ParametrosAverias(0, 8, 2, "15:00", 4, 0.5, 4.0, 4.0).validar());
        String mensaje = assertThrows(IllegalArgumentException.class,
                () -> new ParametrosAverias(2, 8, 2, "25:00", 4, 0.5, 4.0, 4.0).validar()).getMessage();
        assertTrue(mensaje.contains("HH:mm"), mensaje);
    }

    private static Plantilla leer(String json) {
        return JsonMapper.builder().build().readValue(json, Plantilla.class);
    }
}
