package io.github.grapedjuice.ytmrs.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.widget.Toast
import com.llsl.viper4android.ui.screens.main.*
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.ui.AppModel

/** Aeri-hosted ViPER interface. All scalar controls route through the in-process JNI bridge. */
@Composable
internal fun ViperPage(@Suppress("UNUSED_PARAMETER") model: AppModel) {
    val context = LocalContext.current.applicationContext
    val controller = remember(context) { ViperUiController.initialize(context) }
    val state by controller.state.collectAsState()

    val importKernelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) controller.importKernels(uris) { count ->
            Toast.makeText(context, context.getString(R.string.viper_imported_count, count), Toast.LENGTH_SHORT).show()
        }
    }
    val importDdcLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) controller.importVdcs(uris) { count ->
            Toast.makeText(context, context.getString(R.string.viper_imported_count, count), Toast.LENGTH_SHORT).show()
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        EffectSection(
            title = stringResource(R.string.viper_settings_title),
            enabled = state.masterEnable,
            onEnabledChange = controller::setMasterEnabled,
            descriptionRes = R.string.viper_master_desc,
            icon = Icons.Default.GraphicEq,
            toggleOnly = true,
        ) {}

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = {
                importKernelLauncher.launch(arrayOf("audio/wav", "audio/x-wav", "application/octet-stream", "*/*"))
            }) { Text(stringResource(R.string.viper_import_kernel)) }
            OutlinedButton(onClick = {
                importDdcLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
            }) { Text(stringResource(R.string.viper_import_ddc)) }
        }

        Text(
            text = stringResource(R.string.viper_stereo_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )

        MasterLimiterRows(state, controller)
        PlaybackGainSection(state, controller)
        LUFSTargetingSection(state, controller)
        MultibandCompressorSection(state, controller)
        FetCompressorSection(state, controller)
        SpectrumExtensionSection(state, controller)
        EqualizerSection(state, controller)
        DynamicEqSection(state, controller)
        DdcSection(state, controller)
        ConvolverSection(state, controller)
        FieldSurroundSection(state, controller)
        DiffSurroundSection(state, controller)
        StereoImagerSection(state, controller)
        HeadphoneSurroundSection(state, controller)
        ReverberationSection(state, controller)
        DynamicSystemSection(state, controller)
        TubeSimulatorSection(state, controller)
        PsychoacousticBassSection(state, controller)
        ViperBassSection(state, controller)
        ViperBassMonoSection(state, controller)
        ViperClaritySection(state, controller)
        AuditoryProtectionSection(state, controller)
        AnalogXSection(state, controller)
        SpeakerOptSection(state, controller)

        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.viper_file_effects_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
    }
}
