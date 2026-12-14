package pe.edu.pucp.sisrap.configuracionoperativa.infraestructura;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.Plantilla;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.SemaforoAlmacenes;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.SemaforoVehiculos;
import pe.edu.pucp.sisrap.parametros.dominio.MargenSeguridad;

/** Las plantillas ya guardadas deben seguir cargando cuando se agregan parámetros. */
class PlantillaEscenarioTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void plantillaAntiguaTomaLosRangosPorDefectoDeAlmacenes() {
        Plantilla leida = json.readValue("""
                {"escenario":"SIMULACION_CINCO_DIAS","anchoKm":70,"altoKm":50,"almacenes":[],"flota":[],
                 "semaforoVehiculos":{"amarilloDesdePct":40,"rojoDesdePct":70}}
                """, Plantilla.class);

        assertEquals(new SemaforoVehiculos(40, 70), leida.semaforoVehiculos());
        assertEquals(new SemaforoAlmacenes(50, 80), leida.semaforoAlmacenes());
    }

    @Test
    void conservaLosRangosGuardados() {
        Plantilla original = json.readValue("""
                {"escenario":"SIMULACION_CINCO_DIAS","anchoKm":70,"altoKm":50,"almacenes":[],"flota":[],
                 "semaforoAlmacenes":{"amarilloDesdePct":30,"rojoDesdePct":60}}
                """, Plantilla.class);

        assertEquals(new SemaforoAlmacenes(30, 60), original.semaforoAlmacenes());
        assertEquals(original, json.readValue(json.writeValueAsString(original), Plantilla.class));
    }

    @Test
    void validaLosRangosDeAlmacenes() {
        assertDoesNotThrow(() -> new SemaforoAlmacenes(1, 100).validar());
        assertThrows(IllegalArgumentException.class, () -> new SemaforoAlmacenes(0, 80).validar());
        assertThrows(IllegalArgumentException.class, () -> new SemaforoAlmacenes(80, 80).validar());
        String mensaje = assertThrows(IllegalArgumentException.class,
                () -> new SemaforoAlmacenes(50, 101).validar()).getMessage();
        assertTrue(mensaje.contains("almacenes"), mensaje);
    }

    @Test
    void plantillaAntiguaTomaElMargenDeSeguridadPorDefecto() {
        Plantilla leida = json.readValue("""
                {"escenario":"SIMULACION_CINCO_DIAS","anchoKm":70,"altoKm":50,"almacenes":[],"flota":[]}
                """, Plantilla.class);
        assertEquals(new MargenSeguridad(1.0, 0.25), leida.margenSeguridad());
    }

    @Test
    void conservaYValidaElMargenDeSeguridadGuardado() {
        Plantilla original = json.readValue("""
                {"escenario":"SIMULACION_CINCO_DIAS","anchoKm":70,"altoKm":50,"almacenes":[],"flota":[],
                 "margenSeguridad":{"margenMinimoHoras":2.5,"fraccionPlazo":0.1}}
                """, Plantilla.class);
        assertEquals(new MargenSeguridad(2.5, 0.1), original.margenSeguridad());
        assertEquals(original, json.readValue(json.writeValueAsString(original), Plantilla.class));

        assertDoesNotThrow(() -> MargenSeguridad.NINGUNO.validar());
        assertThrows(IllegalArgumentException.class, () -> new MargenSeguridad(-1, 0.25).validar());
        assertThrows(IllegalArgumentException.class, () -> new MargenSeguridad(1, 0.95).validar());
    }
}
