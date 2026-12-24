package com.tinysmartapps.kestra.fileferry;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import io.kestra.core.models.annotations.PluginProperty;
import lombok.Builder;

import java.io.InputStream;
import java.net.URI;

@Getter
@SuperBuilder
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(title = "Share a file with FileFerry", description = "Upload a Kestra file in parts, verify SHA-256 and return an expiring link.")
@Plugin(examples = @Example(
    title = "Share a workflow input for one day",
    full = true,
    code = """
        id: share_file
        namespace: company.team

        inputs:
          - id: report
            type: FILE

        tasks:
          - id: share
            type: com.tinysmartapps.kestra.fileferry.ShareFile
            uploadToken: "{{ secret('FILEFERRY_TOKEN') }}"
            from: "{{ inputs.report }}"
            fileName: sales-report.csv
        """
))
public class ShareFile extends Task implements RunnableTask<ShareFile.Output> {
    @NotNull
    @Schema(title = "FileFerry upload token", description = "Use a Kestra secret copied from FileFerry settings.", format = "password")
    private Property<String> uploadToken;

    @NotNull
    @PluginProperty(internalStorageURI = true)
    @Schema(title = "File in Kestra internal storage", description = "Use a FILE input or a previous task's kestra:/// URI.")
    private Property<String> from;

    @Schema(title = "Download file name", description = "Include the extension. Defaults to the name in internal storage.")
    private Property<String> fileName;

    @Builder.Default
    @Schema(title = "Days to keep the file", minimum = "1", maximum = "365", defaultValue = "1")
    private Property<Integer> keepForDays = Property.ofValue(1);

    @Schema(title = "Optional download password", description = "Use a separate Kestra secret for the recipient password.", format = "password")
    private Property<String> password;

    @Builder.Default
    @Schema(title = "Skip the branded page", description = "Password protection still applies.", defaultValue = "false")
    private Property<Boolean> directDownload = Property.ofValue(false);

    @Schema(title = "Public HTTPS image URL for the download page")
    private Property<String> logoUrl;

    @Override
    public Output run(RunContext context) throws Exception {
        URI source = storageUri(context.render(from).as(String.class).orElseThrow());
        String token = context.render(uploadToken).as(String.class).orElseThrow();
        String name = context.render(fileName).as(String.class).map(String::strip)
            .filter(s -> !s.isEmpty()).orElseGet(() -> source.getPath().substring(source.getPath().lastIndexOf('/') + 1));
        int days = context.render(keepForDays).as(Integer.class).orElse(1);
        String pass = context.render(password).as(String.class).orElse(null);
        boolean direct = context.render(directDownload).as(Boolean.class).orElse(false);
        String logo = context.render(logoUrl).as(String.class).orElse(null);

        long size = context.storage().getAttributes(source).getSize();
        try (InputStream stream = context.storage().getFile(source); var http = FileFerryClient.open(context)) {
            return new FileFerryClient(token, http).share(stream, size, name, days, pass, direct, logo);
        }
    }

    static URI storageUri(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException ignored) {
            throw new IllegalArgumentException("Provide a valid Kestra internal storage URI.");
        }
        if (!"kestra".equals(uri.getScheme()) || uri.getAuthority() != null || uri.getPath() == null
            || !uri.getPath().startsWith("/") || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Select a file in Kestra internal storage.");
        }
        return uri;
    }

    public record Output(
        @Schema(title = "Temporary download link") String downloadUrl,
        @Schema(title = "Shared file name") String fileName,
        @Schema(title = "File size in bytes") long fileSize,
        @Schema(title = "Link lifetime in days") int keepForDays
    ) implements io.kestra.core.models.tasks.Output {}
}
