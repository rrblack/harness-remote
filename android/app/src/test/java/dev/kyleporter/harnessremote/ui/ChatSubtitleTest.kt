package dev.kyleporter.harnessremote.ui

import dev.kyleporter.harnessremote.net.BionicChat
import dev.kyleporter.harnessremote.net.BionicProject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSubtitleTest {

    private val projects = listOf(
        BionicProject("d49037d8-47f4-5808-9028-c707de117f8f", "No Project"),
        BionicProject("p9", "Android Pai App"),
    )
    private val harnessNames = mapOf("bionic" to "Bionic")

    @Test fun unifiedFormatIsHarnessModelProject() {
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · No Project",
            chatSubtitle(harnessName = "Bionic", model = "Muse-Glimmer-1.5-30B via Basalt", projectName = "No Project"),
        )
    }

    @Test fun folderFillsTheLastSlotWhenThereIsNoProject() {
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · workspace",
            chatSubtitle(harnessName = "Bionic", model = "Muse-Glimmer-1.5-30B via Basalt", folder = "workspace"),
        )
    }

    @Test fun projectWinsOverFolderWhenBothAreKnown() {
        assertEquals(
            "Bionic · Muse · Android Pai App",
            chatSubtitle(harnessName = "Bionic", model = "Muse", projectName = "Android Pai App", folder = "workspace"),
        )
    }

    @Test fun providerIsLabeledInParentheses() {
        assertEquals(
            "Bionic · qwen (LM Studio) · workspace",
            chatSubtitle(harnessName = "Bionic", model = "qwen", provider = "lmstudio", folder = "workspace"),
        )
        assertEquals(
            "Bionic · qwen (Ollama) · workspace",
            chatSubtitle(harnessName = "Bionic", model = "qwen", provider = "ollama", folder = "workspace"),
        )
        assertEquals(
            "Bionic · qwen (custom) · workspace",
            chatSubtitle(harnessName = "Bionic", model = "qwen", provider = "custom", folder = "workspace"),
        )
    }

    @Test fun blankPiecesAreOmittedWithoutDanglingSeparators() {
        assertEquals("Bionic · model", chatSubtitle(harnessName = "Bionic", model = "model"))
        assertEquals("Bionic · No Project", chatSubtitle(harnessName = "Bionic", model = "", projectName = "No Project"))
        assertEquals("model · workspace", chatSubtitle(harnessName = "", model = "model", folder = "workspace"))
        assertEquals("", chatSubtitle(harnessName = "", model = ""))
    }

    @Test fun desktopRowShowsBionicModelAndProject() {
        val row = ChatRow.Desktop(
            key = "d:1",
            title = "Asking about open weight models",
            subtitle = "",
            updatedAt = 10L,
            project = BionicProject("p1", "No Project"),
            chat = BionicChat("c1", "Asking about open weight models", "Muse-Glimmer-1.5-30B via Basalt", 10L, "xhigh"),
        )
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · No Project",
            row.rowSubtitle(harnessNames = harnessNames, projects = projects),
        )
        // Defaults still name the harness Bionic even before hello has answered.
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · No Project",
            row.rowSubtitle(),
        )
    }

    @Test fun bridgeRowResolvesItsBionicProjectInsteadOfTheFolder() {
        val row = testBridgeRow(
            model = "Muse-Glimmer-1.5-30B via Basalt",
            cwd = "C:\\Users\\Kyle\\.lmstudio\\apps\\bionic\\projects\\d49037d8-47f4-5808-9028-c707de117f8f\\workspace",
            bionicProject = "d49037d8-47f4-5808-9028-c707de117f8f",
        )
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · No Project",
            row.rowSubtitle(harnessNames = harnessNames, projects = projects),
        )
    }

    @Test fun bridgeAndDesktopRowsForTheSameBionicChatReadIdentically() {
        val bridge = testBridgeRow(
            id = "s1",
            model = "Muse-Glimmer-1.5-30B via Basalt",
            cwd = "C:\\Users\\Kyle\\workspace",
            bionicProject = "p9",
        )
        val desktop = testDesktopRow(
            id = "c1",
            model = "Muse-Glimmer-1.5-30B via Basalt",
            projectId = "p9",
            projectName = "Android Pai App",
        )
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · Android Pai App",
            bridge.rowSubtitle(harnessNames = harnessNames, projects = projects),
        )
        assertEquals(
            bridge.rowSubtitle(harnessNames = harnessNames, projects = projects),
            desktop.rowSubtitle(harnessNames = harnessNames, projects = projects),
        )
    }

    @Test fun bridgeRowFallsBackToFolderWhenProjectIsBlankOrUnknown() {
        val plain = testBridgeRow(cwd = "C:\\Users\\Kyle\\workspace", bionicProject = "")
        assertEquals("Bionic · Muse-Glimmer-1.5-30B via Basalt · workspace", plain.rowSubtitle(harnessNames = harnessNames, projects = projects))

        val unknown = testBridgeRow(cwd = "C:\\Users\\Kyle\\workspace", bionicProject = "not-a-known-project")
        assertEquals("Bionic · Muse-Glimmer-1.5-30B via Basalt · workspace", unknown.rowSubtitle(harnessNames = harnessNames, projects = projects))
    }

    @Test fun hiddenBuiltinProjectsStillResolveByName() {
        val orchestration = testBridgeRow(bionicProject = "635e2fda-18a1-5f72-b988-792a1a749cac")
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · Orchestration",
            orchestration.rowSubtitle(harnessNames = harnessNames, projects = emptyList()),
        )
        val default = testBridgeRow(bionicProject = "default-project-identifier")
        assertEquals(
            "Bionic · Muse-Glimmer-1.5-30B via Basalt · Default",
            default.rowSubtitle(harnessNames = harnessNames, projects = emptyList()),
        )
    }

    @Test fun bridgeRowShowsProviderLabel() {
        val local = testBridgeRow(harness = "bionic", model = "qwen", provider = "lmstudio", cwd = "C:\\w\\workspace")
        assertEquals(
            "Bionic · qwen (LM Studio) · workspace",
            local.rowSubtitle(harnessNames = harnessNames, projects = emptyList()),
        )
    }

    @Test fun projectNameResolutionAndFilterLabels() {
        assertEquals("No Project", bionicProjectDisplayName("d49037d8-47f4-5808-9028-c707de117f8f", emptyList()))
        assertEquals("Orchestration", bionicProjectDisplayName("635e2fda-18a1-5f72-b988-792a1a749cac", emptyList()))
        assertEquals("Default", bionicProjectDisplayName("default-project-identifier", emptyList()))
        assertEquals("Android Pai App", bionicProjectDisplayName("p9", projects))
        assertEquals("", bionicProjectDisplayName("", projects))
        assertEquals("", bionicProjectDisplayName("unknown", projects))

        // The catalog's name wins if it ever disagrees with the built-in fallback.
        val renamed = listOf(BionicProject("default-project-identifier", "Scratch"))
        assertEquals("Scratch", bionicProjectDisplayName("default-project-identifier", renamed))

        assertEquals("Android Pai App", bionicProjectLabel("p9", projects))
        assertEquals("Project abcdef12", bionicProjectLabel("abcdef1234567890", projects))
    }
}
