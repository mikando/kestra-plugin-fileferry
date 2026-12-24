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

@Getter
@SuperBuilder
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(title = "Check FileFerry credits", description = "Read remaining storage in byte-days and download traffic in bytes.")
@Plugin(examples = @Example(
    title = "Read the available balance without creating a share",
    full = true,
    code = """
        id: fileferry_balance
        namespace: company.team

        tasks:
          - id: credits
            type: com.tinysmartapps.kestra.fileferry.GetCredits
            uploadToken: "{{ secret('FILEFERRY_TOKEN') }}"
        """
))
public class GetCredits extends Task implements RunnableTask<GetCredits.Output> {
    @NotNull
    @Schema(title = "FileFerry upload token", description = "Use a Kestra secret copied from FileFerry settings.", format = "password")
    private Property<String> uploadToken;

    @Override
    public Output run(RunContext context) throws Exception {
        String token = context.render(uploadToken).as(String.class).orElseThrow();
        try (var http = FileFerryClient.open(context)) {
            return new FileFerryClient(token, http).credits();
        }
    }

    public record Output(
        @Schema(title = "Remaining storage in byte-days") long remainingStorageByteDays,
        @Schema(title = "Remaining download traffic in bytes") long remainingBandwidthBytes
    ) implements io.kestra.core.models.tasks.Output {}
}
