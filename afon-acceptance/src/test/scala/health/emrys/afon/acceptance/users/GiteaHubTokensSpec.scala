package health.emrys.afon.acceptance.users

import health.emrys.afon.acceptance.ContainerHelper
import health.emrys.afon.acceptance.fixtures.SpecPretifier
import health.emrys.afon.acceptance.tags.Users
import org.scalatest.GivenWhenThen
import org.testcontainers.containers.GenericContainer

import java.nio.file.{Files, Path}
import scala.sys.process.{Process, ProcessLogger}

/**
 * The hub's `afon_git.py`, which makes a member's account and token in Gitea when their notebook starts, against the Gitea that the chart runs, in docker,
 * so that how Gitea answers its calls is found here, not after a deploy.  Runs the module with python3, as the hub does, and git as a notebook does, so
 * needs python3 and git installed, else it fails.
 */
@Users
class GiteaHubTokensSpec extends SpecPretifier with GivenWhenThen {

  "The hub" should {
    "make a member's account and token in Gitea, which git in their notebook uses" in {
      val missing = Seq("python3", "git").filter(tool => Process(Seq(tool, "--version")).!(ProcessLogger(_ => ())) != 0)
      if (missing.nonEmpty) {
        fail(s"Needs ${missing.mkString(", ")} installed")
      }

      Given(s"a Gitea with its admin, and ${ContainerHelper.GITEA_MEMBER}, an account that users.csv made, which has the email of a member")
      val gitea: GenericContainer[_] = ContainerHelper.instance.startGitea()
      val url = s"http://${gitea.getHost}:${gitea.getMappedPort(ContainerHelper.GITEA_PORT)}"

      When("the hub makes tokens for that member, for another member who has no account, and again for the first")
      val dir = Files.createTempDirectory("afon-git-hub")
      Seq("/jupyterhub/afon_git.py", "/jupyterhub/afon_desktop.py", "/gitea/afon_git_harness.py").foreach(copyTo(dir, _))
      val output = new StringBuilder
      def collect(line: String): Unit = { output.append(line).append('\n'); () }
      val exit = Process(Seq("python3", "afon_git_harness.py"), dir.toFile,
                         "AFON_GITEA_URL" -> url,
                         "AFON_GITEA_ADMIN_USER" -> ContainerHelper.GITEA_ADMIN,
                         "AFON_GITEA_ADMIN_PASSWORD" -> ContainerHelper.GITEA_ADMIN_PASSWORD)
        .!(ProcessLogger(collect, collect))

      Then("the account of the email is used, a new member's is made, a token replaces the last, and git uses it to push, and refuses a wrong one")
      info(output.toString())
      assert(exit == 0, output.toString())
      assert(output.toString().contains("OK an account that has the email is used, not another made"))
      assert(output.toString().contains("OK an account is made for a member that has none"))
      assert(output.toString().contains("OK the token is replaced"))
      assert(output.toString().contains("OK a repository is made by pushing with the token of the hub"))
      assert(output.toString().contains("OK git is refused with a wrong token"))
    }
  }

  private def copyTo(dir: Path, resource: String): Unit = {
    val in = getClass.getResourceAsStream(resource)
    assert(in != null, s"no $resource on the classpath")
    try { Files.write(dir.resolve(resource.substring(resource.lastIndexOf('/') + 1)), in.readAllBytes()); () }
    finally in.close()
  }
}
